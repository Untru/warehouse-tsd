"""Prepare a Warehouse TSD extension source tree for Russian or English metadata."""

import argparse
from pathlib import Path
import re
import shutil
import xml.etree.ElementTree as ET


SOURCE = Path(__file__).resolve().parent / "src"
ADOPTED_NAMES = {
    "Files": "Файлы",
    "FilesVersions": "ВерсииФайлов",
    "InventoryTransfer": "ПеремещениеТоваров",
    "VendorInvoice": "ПриобретениеТоваровУслуг",
    "ReturnOfGoodsFromCustomer": "ВозвратТоваровОтКлиента",
    "RequestForReturnOfGoodsFromCustomer": "ЗаявкаНаВозвратТоваровОтКлиента",
    "ReceiptOfGoodsFromCustodian": "ПоступлениеТоваровОтХранителя",
    "ByAssemblyDisassemblyOrder": "ЗаказНаСборку",
    "SaleAdjustment": "КорректировкаРеализации",
    "TransferOrder": "ЗаказНаПеремещение",
    "AssemblyFromComponents": "СборкаТоваров",
    "GoodsReceiptForStorage": "ПриемкаТоваровНаХранение",
    "OtherGoodsRecordingAsReceived": "ПрочееОприходованиеТоваров",
    "GoodsToReceive": "ТоварыКПоступлению",
    "ProductStock": "ТоварыНаСкладах",
    "Companies": "Организации",
    "GoodsIssueNote": "РасходныйОрдерНаТовары",
    "GoodsReceiptNote": "ПриходныйОрдерНаТовары",
    "InventoryRecount": "ПересчетТоваров",
    "ItemsBarcodes": "ШтрихкодыНоменклатуры",
    "ItemsCharacteristics": "ХарактеристикиНоменклатуры",
    "PackagesAndUnitsOfMeasure": "УпаковкиЕдиницыИзмерения",
    "PeripheralsPortableDataCollectionTerminal16": "ПодключаемоеОборудованиеТерминалСбораДанных16",
    "Products": "Номенклатура",
    "PurchaseOrder": "ЗаказПоставщику",
    "SalesOrder": "ЗаказКлиента",
    "StorageBins": "СкладскиеЯчейки",
    "Users": "Пользователи",
    "Warehouses": "Склады",
}
RU_BSL_NAMES = ADOPTED_NAMES | {
    "RegisterChangesForDataExchange": "РегистрацияИзмененийДляОбменаДанными",
    "GoodsIssueNoteStatuses": "СтатусыРасходныхОрдеров",
    "InventoryRecountStatuses": "СтатусыПересчетовТоваров",
    "ForPicking": "КОтбору",
    "DuringChecking": "ВПроцессеПроверки",
    "ForChecking": "КПроверке",
    "Verified": "Проверен",
    "ToShip": "КОтгрузке",
    "Shipped_": "Отгружен",
    "ActionsWithGoodsIssueNoteRows": "ДействияСоСтрокамиОрдеровНаОтгрузку",
    "Action": "Действие",
    "Pick": "Отобрать",
    "Ship": "Отгрузить",
    "BatchesIndicationStatus": "СтатусУказанияСерий",
    "DateOfShipment": "ДатаОтгрузки",
    "PackingListParent": "УпаковочныйЛистРодитель",
    "ThisIsAPackingList": "ЭтоУпаковочныйЛист",
    "ThisIsInternalRowOfEmptyPackingList": "ЭтоСлужебнаяСтрокаПустогоУпаковочногоЛиста",
    "UseBinLocationWarehousing": "ИспользоватьАдресноеХранение",
    "InProgress": "ВРаботе",
    "EnteringResults": "ВнесениеРезультатов",
    "AcceptsBalance": "ПринимаетсяОстаток",
    "BusinessOperation": "ХозяйственнаяОперация",
    "DateOfReceipt": "ДатаПоступления",
    "DocumentInflow": "ДокументПоступления",
    "GoodsReceiptNotesToRegisterBalance": "КОформлениюОрдеровОстаток",
    "InStock": "ВНаличии",
    "InStockBalance": "ВНаличииОстаток",
    "ToShipBalance": "КОтгрузкеОстаток",
    "Premise": "Помещение",
    "GoodsToReceive": "ТоварыКПоступлению",
    "ProductsServer": "НоменклатураСервер",
    "WarehousesServer": "СкладыСервер",
    "SeriesSpecificationParameters": "ПараметрыУказанияСерий",
    "FillInStatusesForSpecifyingSeries": "ЗаполнитьСтатусыУказанияСерий",
    "Purpose": "Назначение",
    "Accepted": "Принят",
    "AccountingFeature": "ОсобенностьУчета",
    "Barcode": "Штрихкод",
    "Catalog": "Справочник",
    "Cell": "Ячейка",
    "Characteristic": "Характеристика",
    "Comment": "Комментарий",
    "Company": "Организация",
    "Count": "Количество",
    "CountReal": "КоличествоФакт",
    "Counterparty": "Контрагент",
    "Date": "Дата",
    "DeletionMark": "ПометкаУдаления",
    "Denominator": "Знаменатель",
    "Description": "Наименование",
    "Document": "Документ",
    "FileBinaryData": "ДвоичныеДанныеФайла",
    "AddFileFromHardDrive": "ДобавитьФайлСДиска",
    "MaxFileSize": "МаксимальныйРазмерФайла",
    "FilesFolders": "ПапкиФайлов",
    "CurrentVersion": "ТекущаяВерсия",
    "Extension": "Расширение",
    "FileStorage": "ХранилищеФайла",
    "FilesOperations": "РаботаСФайлами",
    "Goods": "Товары",
    "GoodsMisgradingNote": "ОрдерНаОтражениеПересортицыТоваров",
    "GoodsReceiptNoteStatuses": "СтатусыПриходныхОрдеров",
    "GoodsShortageNote": "ОрдерНаОтражениеНедостачТоваров",
    "GoodsSurplusesNote": "ОрдерНаОтражениеИзлишковТоваров",
    "BatchReceipt": "СерияОприходование",
    "CharacteristicRecordingAsReceived": "ХарактеристикаОприходование",
    "CountRecordingAsReceived": "КоличествоОприходование",
    "ItemVariantsOwner": "ВладелецХарактеристик",
    "NumberOfPackagesReal": "КоличествоУпаковокФакт",
    "Owner": "Владелец",
    "Premise": "Помещение",
    "ProductsRecordingAsReceived": "НоменклатураОприходование",
    "UseWarerooms": "ИспользоватьСкладскиеПомещения",
    "Warerooms": "СкладскиеПомещения",
    "InformationRegister": "РегистрСведений",
    "Invalid": "Недействителен",
    "IsFolder": "ЭтоГруппа",
    "ItemsBatches": "СерииНоменклатуры",
    "ItemsType": "ТипНоменклатуры",
    "ItemsTypes": "ТипыНоменклатуры",
    "Number": "Номер",
    "NumberOfPackages": "КоличествоУпаковок",
    "Numerator": "Числитель",
    "OperationService": "Услуга",
    "Package": "Упаковка",
    "Partner": "Партнер",
    "PicturesFile": "ФайлКартинки",
    "ProductKind": "ВидНоменклатуры",
    "ProductsAttachedFiles": "НоменклатураПрисоединенныеФайлы",
    "Recipient": "Получатель",
    "Ref": "Ссылка",
    "ReferenceOrder": "Распоряжение",
    "Section3": "Секция",
    "Sender": "Отправитель",
    "Series": "Серия",
    "ShippedGoods": "ОтгружаемыеТовары",
    "Status": "Статус",
    "SKU": "Артикул",
    "UnitOfMeasure": "ЕдиницаИзмерения",
    "BatchOwner": "ВладелецСерий",
    "BatchSettingsAreTakenFromOtherItemsKind": "НастройкиСерийБерутсяИзДругогоВидаНоменклатуры",
    "KeepAccountingByBatch": "ИспользоватьСерии",
    "SpecifyNumberWhenRegisteringBatch": "ИспользоватьНомерСерии",
    "UseShelfLifeOnBatchRegistration": "ИспользоватьСрокГодностиСерии",
    "ValidUntil_": "ГоденДо",
    "Warehouse": "Склад",
}


def translate(text, names):
    pattern = re.compile(r"\b(?:" + "|".join(map(re.escape, names)) + r")\b")
    return pattern.sub(lambda match: names[match[0]], text)


def adopted_objects():
    for path in SOURCE.rglob("*.xml"):
        document = ET.parse(path)
        borrowed_id = document.find(".//{*}ExtendedConfigurationObject")
        if borrowed_id is None:
            continue
        object_type = next(iter(document.getroot())).tag.rpartition("}")[2]
        yield object_type, path.stem, borrowed_id.text


def verify_adoption(metadata_info, variant):
    identifiers = {node.attrib["name"]: node.attrib.get("id") for node in ET.parse(metadata_info).iter()
                   if "name" in node.attrib}
    for object_type, name, borrowed_id in adopted_objects():
        target_name = ADOPTED_NAMES.get(name, name) if variant == "ru" else name
        full_name = f"{object_type}.{target_name}"
        if identifiers.get(full_name) != borrowed_id:
            raise ValueError(f"{full_name} is missing or has a different ID in the supplied metadata")


def prepare(variant, output):
    if output == SOURCE or SOURCE in output.parents or output in SOURCE.parents:
        raise ValueError("The output must be outside the maintained source directory")
    if output.exists() and (not output.is_dir() or any(output.iterdir())):
        raise ValueError(f"The output must be an empty directory: {output}")
    for original in SOURCE.rglob("*"):
        if not original.is_file():
            continue
        relative = original.relative_to(SOURCE)
        if variant == "ru":
            relative = Path(*(translate(part, ADOPTED_NAMES) for part in relative.parts))
        destination = output / relative
        destination.parent.mkdir(parents=True, exist_ok=True)
        if variant == "ru" and original.suffix in (".bsl", ".xml"):
            data = original.read_bytes()
            encoding = "utf-8-sig" if data.startswith(b"\xef\xbb\xbf") else "utf-8"
            names = RU_BSL_NAMES if original.suffix == ".bsl" else ADOPTED_NAMES
            converted = translate(data.decode(encoding), names)
            destination.write_bytes(converted.encode(encoding))
        else:
            shutil.copyfile(original, destination)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant", choices=("ru", "en"))
    parser.add_argument("output", type=Path)
    parser.add_argument("--metadata-info", type=Path, help="Verify borrowed objects using ConfigDumpInfo.xml")
    args = parser.parse_args()
    try:
        if args.variant == "ru":
            missing = sorted(name for _, name, _ in adopted_objects() if name not in ADOPTED_NAMES)
            if missing:
                raise ValueError(f"RU names are missing for: {', '.join(missing)}")
        if args.metadata_info is not None:
            verify_adoption(args.metadata_info, args.variant)
        prepare(args.variant, args.output.resolve())
    except (OSError, ValueError, ET.ParseError) as error:
        parser.error(str(error))


if __name__ == "__main__":
    main()
