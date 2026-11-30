import { test, expect } from '../lib/fixtures'
import { step, openApp } from '../lib/steps'

test('Полный цикл приёмки: пользователь -> загрузка накладной -> сканирование на ТСД -> 1С', async ({ page, cap }) => {
  await step(cap, 'Открываем панель управления складом (/admin)', async () => {
    await openApp(page, '/admin', '[data-testid="tab-docs"]')
    await expect(page.locator('#docs-list')).toContainText('ПР-0001482')
  })

  await step(cap, 'Заводим нового кладовщика «Смирнова Анна» (бейдж EMP-77701, PIN 4321)', async () => {
    await page.getByTestId('tab-users').click()
    await page.fill('#u-name', 'Смирнова Анна')
    await page.selectOption('#u-role', 'SHIFT_LEAD')
    await page.fill('#u-badge', 'EMP-77701')
    await page.fill('#u-pin', '4321')
    await page.fill('#u-1c', '1C-SMIRNOVA')
    await page.getByTestId('btn-create-operator').click()
    await expect(page.locator('#users-tbody')).toContainText('Смирнова Анна')
    await expect(page.locator('#users-tbody')).toContainText('EMP-77701')
  })

  await step(cap, 'Загружаем новую приёмку «ПР-ВИДЕО-001» в формате 1С JSON', async () => {
    await page.getByTestId('tab-upload').click()
    const receivingPayload = {
      docNumber: 'ПР-ВИДЕО-001',
      counterpartyName: 'ООО СтройПоставка',
      allowUnexpectedSku: true,
      allowOverReceipt: false,
      lines: [
        { lineId: '1', skuId: 'SKU-001', expectedCellId: 'CELL-A01', plannedQty: 10 },
        { lineId: '2', skuId: 'SKU-002', expectedCellId: 'CELL-B03', plannedQty: 2 },
        {
          lineId: '3',
          skuId: 'SKU-006',
          article: 'ART-6001',
          name: 'Рулетка измерительная 5м',
          barcode: '4607006660003',
          baseUnit: 'шт',
          expectedCellId: 'CELL-C02',
          plannedQty: 3,
        },
      ],
    }
    await page.fill('#import-text', JSON.stringify(receivingPayload, null, 2))
    await page.getByTestId('btn-import-receiving').click()
    await expect(page.locator('#docs-list')).toContainText('ПР-ВИДЕО-001')
  })

  await step(cap, 'Открываем терминал ТСД и входим под кладовщиком EMP-77701 / 4321', async () => {
    await openApp(page, '/tsd?badge=EMP-77701', '[data-testid="btn-login"]')
    await page.fill('#in-badge', 'EMP-77701')
    await page.fill('#in-pin', '4321')
    await page.getByTestId('btn-login').click()
    await expect(page.locator('#view-docs')).toBeVisible()
    await expect(page.locator('#tsd-docs-list')).toContainText('ПР-ВИДЕО-001')
  })

  await step(cap, 'На ТСД появилась приёмка «ПР-ВИДЕО-001» — открываем её в работу', async () => {
    await page.locator('#tsd-docs-list .card', { hasText: 'ПР-ВИДЕО-001' }).click()
    await expect(page.locator('#view-receiving')).toBeVisible()
    await expect(page.locator('#tb-title')).toContainText('ПР-ВИДЕО-001')
    await expect(page.locator('#rec-lines')).toContainText('Болт М8х40')
  })

  await step(cap, 'Пикаем коробку болтов через Broadcast Intent (множитель ×10)', async () => {
    await page.locator('#broadcast-sim-chips .chip', { hasText: '[Короб ×10]' }).click()
    await expect(page.locator('#scan-banner')).toContainText('BROADCAST_INTENT')
    await expect(page.locator('#rec-lines .line-card', { hasText: 'ART-1042' })).toContainText('10 / 10')
  })

  await step(cap, 'Пикаем 2 шуруповёрта через GS1 DataMatrix «Честный ЗНАК»', async () => {
    const gs1Chip = page.locator('#broadcast-sim-chips .chip', { hasText: '[GS1 ЧЗ]' })
    await gs1Chip.click()
    await gs1Chip.click()
    await expect(page.locator('#rec-lines .line-card', { hasText: 'ART-2088' })).toContainText('2 / 2')
  })

  await step(cap, 'Включаем ОФФЛАЙН, вводим 3 рулетки с клавиатуры в Outbox и синхронизируемся', async () => {
    await page.click('#btn-offline')
    await expect(page.locator('#btn-offline')).toHaveText('OFFLINE')

    await page.getByTestId('in-manual-bc').fill('4607006660003')
    await page.getByTestId('in-manual-qty').fill('3')
    await page.getByTestId('btn-manual-add').click()

    await expect(page.locator('#scan-banner')).toContainText('MANUAL_INPUT')
    await expect(page.locator('#btn-sync')).toContainText('Outbox: 1')

    await page.click('#btn-offline')
    await expect(page.locator('#btn-offline')).toHaveText('ONLINE')
    await expect(page.locator('#btn-sync')).toContainText('Outbox: 0')
    await expect(page.locator('#rec-lines .line-card', { hasText: 'ART-6001' })).toContainText('3 / 3')
  })

  await step(cap, 'Завершаем приёмку на ТСД — итог фиксируется в 1С', async () => {
    await page.getByTestId('btn-complete').click()
    await expect(page.locator('#scan-banner')).toContainText('Приёмка завершена!')
    await expect(page.getByTestId('btn-complete')).toContainText('Завершена')
  })

  await step(cap, 'Проверяем в админке статус COMPLETED и сформированный 1С-комит', async () => {
    await openApp(page, '/admin', '[data-testid="tab-docs"]')
    await expect(page.locator('#docs-list')).toContainText('ПР-ВИДЕО-001')
    await expect(page.locator('#docs-list')).toContainText('COMPLETED')
    await page.getByTestId('tab-audit').click()
    await expect(page.locator('#commits-list')).toContainText('ПР-ВИДЕО-001')
  })
})
