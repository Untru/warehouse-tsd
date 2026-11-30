import { defineConfig, devices } from '@playwright/test'
import fs from 'fs'
import path from 'path'

const PORT = 18090
const APP = `http://127.0.0.1:${PORT}`
const TEST_DATA_DIR = path.resolve(__dirname, '.test-data')

function findCachedChromium(): string | undefined {
  const localAppData = process.env.LOCALAPPDATA
  if (!localAppData) return undefined
  const cacheDir = path.join(localAppData, 'ms-playwright')
  if (!fs.existsSync(cacheDir)) return undefined
  const dirs = fs
    .readdirSync(cacheDir)
    .filter((name) => /^chromium-\d+$/.test(name))
    .sort((a, b) => Number(b.split('-')[1]) - Number(a.split('-')[1]))
  for (const dir of dirs) {
    for (const rel of ['chrome-win64/chrome.exe', 'chrome-win/chrome.exe']) {
      const candidate = path.join(cacheDir, dir, rel)
      if (fs.existsSync(candidate)) return candidate
    }
  }
  return undefined
}

const executablePath = findCachedChromium()

export default defineConfig({
  testDir: './scenarios',
  outputDir: './.artifacts',
  timeout: 180_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1,
  reporter: [['list']],
  use: {
    baseURL: APP,
    viewport: { width: 1280, height: 800 },
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
  },
  webServer: {
    command: `python "${path.resolve(__dirname, '../warehouse-bff/run.py')}" --fresh --host 127.0.0.1 --port ${PORT} --db "${path.join(TEST_DATA_DIR, 'warehouse.db')}" --media "${path.join(TEST_DATA_DIR, 'media')}"`,
    url: `${APP}/health`,
    reuseExistingServer: false,
    timeout: 30_000,
  },
  projects: [
    {
      name: 'fast',
      use: {
        ...devices['Desktop Chrome'],
        launchOptions: {
          ...(executablePath ? { executablePath } : {}),
        },
      },
    },
    {
      name: 'video',
      use: {
        ...devices['Desktop Chrome'],
        video: { mode: 'on', size: { width: 1280, height: 800 } },
        launchOptions: {
          ...(executablePath ? { executablePath } : {}),
          slowMo: 260,
        },
      },
    },
  ],
})
