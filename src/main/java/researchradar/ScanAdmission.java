/* 工作台采集准入。旧扫描入口和统一控制台共享一个进程位置。 */
package researchradar;

import java.util.concurrent.Semaphore;

/** 使用容量为一的许可，提交线程取得它，后台线程结束后归还。 */
final class ScanAdmission {
    /** 单工作位，无候补队列。 */
    private final Semaphore active = new Semaphore(1);

    /** @return 是否取得唯一采集位置 */
    boolean tryAcquire() { return active.tryAcquire(); }

    /** 已接纳工作从 finally 归还许可。 */
    void release() { active.release(); }
}
