// JUnit 提供随机端口与隔离 schema。缺少它们即中止，防止误操作日常运行实例。
import { defineConfig } from '@playwright/test'
if (!process.env.RADAR_BROWSER_URL || !process.env.RADAR_BROWSER_DIRECTORY) throw new Error('请通过 WorkbenchBrowserIT 启动浏览器验收')
export default defineConfig({
  testDir: 'e2e',
  workers: 1,
  retries: 0,
  timeout: 85000,
  use: {
    baseURL: process.env.RADAR_BROWSER_URL,
    channel: process.env.RADAR_BROWSER_CHANNEL ?? 'chrome',
    viewport: { width: 1440, height: 960 },
    headless: process.env.RADAR_BROWSER_HEADFUL !== '1',
    locale: 'zh-CN'
  }
})
