/* 候选模型：为两个适配器保留出版原文、字段出处与可解释的精度。 */
package researchradar;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.Year;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalQueries;

/** 出版证据的值对象。仅在判断精度时解析，展示时始终使用原文。
 * @param field 记录中的字段出处
 * @param raw 已解码的非空原文
 * @param precision 当前解析器能识别的表示形式 */
record PublicationDate(String field, String raw, Precision precision) {
    /** 日期范围保留两个端点的原始精度，未识别值也能回查。 */
    enum Precision {
        YEAR("年"), MONTH("年月"), DAY("日"), DATE_TIME("日期时间"), RANGE("范围"), UNRECOGNIZED("无法可靠解释");

        /** 报告显示的中文精度。 */
        final String label;

        /** @param label 面向读者的精度名称 */
        Precision(String label) {
            this.label = label;
        }
    }

    /** @param field 适配器选中的字段
     * @param raw 出版原文，空串表示未提供
     * @return 带精度的值，缺失时为 null */
    static PublicationDate read(String field, String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        Precision precision = Precision.UNRECOGNIZED;
        String[] ends = raw.split("/", -1);
        try {
            Endpoint start = Endpoint.parse(ends[0], false);
            if (ends.length == 1) {
                precision = start.precision();
            } else if (ends.length == 2 && start.precedesOrEquals(Endpoint.parse(ends[1], true))) {
                precision = Precision.RANGE;
            }
        } catch (DateTimeParseException invalid) {
            // 自由文本、无效闰日或错误的范围端点仍保留原文，留给读者判断。
        }
        if (field.equals("publicationYear") && precision != Precision.YEAR) {
            precision = Precision.UNRECOGNIZED;
        }
        return new PublicationDate(field, raw, precision);
    }

    /** 仅用于语法和范围校验的临时端点。补出的范围边界不会写进候选。
     * @param precision 单值的实际精度
     * @param bound 该精度可能涵盖的最早或最晚本地时刻
     * @param offset 原文提供的 UTC 偏移，缺失为 null */
    private record Endpoint(Precision precision, LocalDateTime bound, ZoneOffset offset) {
        /** 由日历 API 检查真实年月日；日期时间只解析一次，保留有无时区的区别。
         * @param raw 候选中的一个出版值或范围端点
         * @param last 是否取结束端点对应期间的末尾
         * @return 供分类或顺序比较的临时端点
         * @throws DateTimeParseException 语法不受支持或日历值无效 */
        static Endpoint parse(String raw, boolean last) {
            if (raw.contains("T")) {
                var time = DateTimeFormatter.ISO_DATE_TIME.parse(raw);
                return new Endpoint(Precision.DATE_TIME, LocalDateTime.from(time), time.query(TemporalQueries.offset()));
            }
            Precision precision;
            LocalDate date;
            if (raw.matches("[0-9]{4}")) {
                Year year = Year.parse(raw);
                date = year.atDay(last ? year.length() : 1);
                precision = Precision.YEAR;
            } else if (raw.matches("[0-9]{4}-[0-9]{2}")) {
                YearMonth month = YearMonth.parse(raw);
                date = last ? month.atEndOfMonth() : month.atDay(1);
                precision = Precision.MONTH;
            } else {
                date = LocalDate.parse(raw);
                precision = Precision.DAY;
            }
            return new Endpoint(precision, date.atTime(last ? LocalTime.MAX : LocalTime.MIN), null);
        }

        /** 双方都提供偏移时比较 UTC 时刻；两者都缺偏移时比较日历边界。
         * @param end 已通过日历校验的结束端点
         * @return 能确认该范围的起点不晚于终点 */
        boolean precedesOrEquals(Endpoint end) {
            if (offset == null || end.offset == null) {
                return offset == end.offset && !bound.isAfter(end.bound);
            }
            return !bound.toInstant(offset).isAfter(end.bound.toInstant(end.offset));
        }
    }
}
