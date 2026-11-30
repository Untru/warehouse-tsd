import { rm, mkdir } from 'fs/promises'
import path from 'path'

/**
 * Сброс изолированной тестовой БД перед прогоном, чтобы сценарий всегда стартовал
 * с чистого детерминированного seed-состояния и не трогал рабочую БД.
 */
export default async function globalSetup() {
  const testDataDir = path.resolve(__dirname, '..', '.test-data')
  await rm(testDataDir, { recursive: true, force: true })
  await mkdir(testDataDir, { recursive: true })
}
