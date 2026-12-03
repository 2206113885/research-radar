// 网络输入从 unknown 开始。小型读取器同时产生 DTO 类型和运行时检查，无需引入验证库。
export type Reader<T> = (input: unknown) => T
function invalid(expected: string): never { throw new Error('服务响应格式异常，应为' + expected) }
export function object(input: unknown): Record<string, unknown> {
  if (!input || typeof input !== 'object' || Array.isArray(input)) return invalid('对象')
  return input as Record<string, unknown>
}
export const str: Reader<string> = v => typeof v === 'string' ? v : invalid('文本')
export const num: Reader<number> = v => typeof v === 'number' && Number.isSafeInteger(v) && v >= 0 ? v : invalid('非负整数')
export const bool: Reader<boolean> = v => typeof v === 'boolean' ? v : invalid('布尔值')
export const nullable = <T>(read: Reader<T>): Reader<T | null> => v => v == null ? null : read(v)
export const list = <T>(read: Reader<T>): Reader<T[]> => v => Array.isArray(v) ? v.map(read) : invalid('列表')
export const dict = <T>(read: Reader<T>): Reader<Record<string, T>> => v =>
  Object.fromEntries(Object.entries(object(v)).map(([key, value]) => [key, read(value)]))
// 只有 schema 指定的字段经过对应读取器后才可转为推导出的映射类型。
export function shape<S extends Record<string, Reader<unknown>>>(schema: S) {
  return (input: unknown) => {
    const row = object(input)
    return Object.fromEntries(Object.entries(schema).map(([key, read]) => [key, read(row[key])])) as {
      [K in keyof S]: ReturnType<S[K]>
    }
  }
}
