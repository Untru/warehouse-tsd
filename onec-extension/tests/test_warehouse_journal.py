"""Exercise the native warehouse journal in a rollback transaction on an isolated RU/EN test copy.

Set WAREHOUSE_TSD_TEST_CONNECTION to a 1C COM connection string for that copy.
On Windows, run python test_warehouse_journal.py ru (or en).
--sources-only verifies the synthetic native source fixture before installing the extension.
"""
import argparse
import os
import threading
from datetime import datetime, timedelta
from time import perf_counter
from uuid import uuid4

import pythoncom
import win32com.client


def guid(c, value):
    return str(c.String(value.UUID())).lower()


def query(c, text, **params):
    q = c.NewObject("Query")
    q.Text = text
    for key, value in params.items():
        q.SetParameter(key, value)
    return q.Execute().Select()


def catalog_item(c, name, label):
    obj = getattr(c.Catalogs, name).CreateItem()
    obj.DataExchange.Load = True
    obj.Description = f"TSD rollback {label} {uuid4().hex[:8]}"
    obj.Write()
    return obj.Ref


def counts(c, document_name, field, w):
    result = query(c, f"SELECT COUNT(*) AS N FROM Document.{document_name} AS D WHERE D.{field}=&W", W=w)
    assert result.Next()
    return result.N


def inventory_rights(c, warehouse, company):
    def array(*items):
        values = c.NewObject("Array")
        for item in items:
            values.Add(item)
        return values

    rule = c.NewObject("Structure")
    rule.Insert("operations", array("INVENTORY"))
    rule.Insert("warehouses", array(warehouse))
    rule.Insert("organizations", array(company))
    rule.Insert("allWarehouses", False)
    rule.Insert("allOrganizations", False)
    rights = c.NewObject("Structure")
    rights.Insert("Роль", "OPERATOR")
    rights.Insert("СкладТерминала", warehouse)
    rights.Insert("accessRules", array(rule))
    return rights


def concurrent_rollback(connection, lang):
    name = "Склады" if lang == "ru" else "Warehouses"
    key = str(uuid4())
    first = win32com.client.Dispatch("V83.COMConnector").Connect(connection)
    wh = getattr(first.Catalogs, name).GetRef(first.NewObject("UUID", key))
    ready, proceed, attempted, acquired = (threading.Event() for _ in range(4))
    errors = []

    def second_session():
        pythoncom.CoInitialize()
        try:
            c = win32com.client.Dispatch("V83.COMConnector").Connect(connection)
            other = getattr(c.Catalogs, name).GetRef(c.NewObject("UUID", key))
            ready.set()
            assert proceed.wait(60)
            attempted.set()
            c.BeginTransaction()
            try:
                c.ТСД_ЖурналСервер.ЗаблокироватьСклад(other)
                acquired.set()
                assert c.ТСД_ЖурналСервер.ПозицияСклада(other) == 0
            finally:
                c.RollbackTransaction()
        except BaseException as error:
            errors.append(error)
            ready.set()
        finally:
            pythoncom.CoUninitialize()

    worker = threading.Thread(target=second_session, daemon=True)
    worker.start()
    assert ready.wait(90)
    if errors:
        raise errors[0]
    first.BeginTransaction()
    try:
        first.ТСД_ЖурналСервер.ЗаблокироватьСклад(wh)
        row = first.InformationRegisters.ТСД_ПозицииСкладов.CreateRecordManager()
        row.Склад = wh
        row.Версия = 41
        row.Write()
        proceed.set()
        assert attempted.wait(10)
        assert not acquired.wait(1), "A second transaction advanced an uncommitted warehouse head"
    finally:
        first.RollbackTransaction()
    worker.join(60)
    assert not worker.is_alive()
    if errors:
        raise errors[0]
    assert acquired.is_set()
    assert first.ТСД_ЖурналСервер.ПозицияСклада(wh) == 0
    print("Two native sessions: second warehouse writer waited for rollback, observed head 0", flush=True)


def exercise(c, lang, sources_only):
    if lang == "ru":
        warehouse_name, doc_name, wh, status = "Склады", "ПересчетТоваров", "Склад", "Статус"
        statuses = c.Enums.СтатусыПересчетовТоваров
        active, closed = statuses.ВРаботе, statuses.Выполнено
    else:
        warehouse_name, doc_name, wh, status = "Warehouses", "InventoryRecount", "Warehouse", "Status"
        statuses = c.Enums.InventoryRecountStatuses
        active, closed = statuses.InProgress, statuses.Completed2

    manager = getattr(c.Documents, doc_name)
    journal = None if sources_only else c.ТСД_ЖурналСервер
    c.BeginTransaction()
    warehouses = []
    companies = []
    try:
        for n in range(60):
            warehouses.append(catalog_item(c, warehouse_name, f"warehouse {n + 1}"))
        w1, w2 = warehouses[:2]
        # The native RU recount has an organization field. The EN configuration does not.
        if lang == "ru":
            companies = [catalog_item(c, "Организации", f"company {n + 1}") for n in range(2)]
        docs = []
        for i, wh_ref in enumerate([w1] * 120 + warehouses[1:]):
            doc = manager.CreateDocument()
            doc.DataExchange.Load = True
            doc.Date = datetime.now() - timedelta(days=180)
            setattr(doc, wh, wh_ref)
            if companies:
                doc.Организация = companies[i % 2]
            setattr(doc, status, active)
            doc.Posted = True
            doc.Write()
            assert doc.Ref.Posted, "Fixture must be posted"
            docs.append(doc.Ref)
        assert counts(c, doc_name, wh, w1) == 120
        assert counts(c, doc_name, wh, w2) == 1
        print("Created 179 posted warehouse tasks dated 180 days ago in 60 native warehouses", flush=True)
        if sources_only:
            return

        def snapshot(w):
            values = journal.Снимок(w)
            return {values.Get(i).ИдЗадания: int(values.Get(i).Версия) for i in range(values.Count())}

        def changes(w, pos, limit=50):
            values = journal.Изменения(w, pos, limit)
            return [(values.Get(i).ИдЗадания, int(values.Get(i).Версия), values.Get(i).Карточка)
                    for i in range(values.Count())]

        started = perf_counter()
        journal.ПодготовитьСклад(w1)
        first_poll = perf_counter() - started
        for other, expected in zip(warehouses[1:], docs[120:]):
            journal.ПодготовитьСклад(other)
            assert set(snapshot(other)) == {guid(c, expected)}
        assert set(snapshot(w1)) == {guid(c, doc) for doc in docs[:120]}
        assert set(snapshot(w2)) == {guid(c, docs[120])}
        rows = []
        cursor = 0
        for length in (50, 50, 20):
            page = changes(w1, cursor)
            assert len(page) == length
            rows.extend(page)
            cursor = page[-1][1]
        assert [version for _, version, _ in rows] == list(range(1, 121))
        assert len({key for key, _, _ in rows}) == 120
        if companies:
            allowed_company = guid(c, companies[0])
            rights = inventory_rights(c, guid(c, w1), allowed_company)
            permitted = c.ТСД_ПраваСервер.ДокументРазрешенОператору
            visible = {key for key, _, card in rows if permitted(card, rights)}
            assert visible == {guid(c, doc) for doc in docs[:120:2]}
            assert not permitted(changes(w2, 0, 1)[0][2], rights)
        started = perf_counter()
        journal.ПодготовитьСклад(w1)
        empty_poll = perf_counter() - started
        print(f"Prepare 120 tasks: {first_poll:.3f}s, subsequent empty poll: {empty_poll:.3f}s", flush=True)
        assert not changes(w1, cursor)
        assert journal.ПозицияСклада(w1) == cursor == 120

        moved = docs[0].GetObject()
        moved.DataExchange.Load = True
        setattr(moved, wh, w2)
        moved.Write()
        journal.ПодготовитьСклад(w2)
        removed, = changes(w1, cursor)
        added, = changes(w2, 1)
        assert removed[:2] == (guid(c, moved.Ref), cursor + 1) and removed[2] is None
        assert added[:2] == (guid(c, moved.Ref), 2) and added[2].warehouseId == guid(c, w2)
        assert len(snapshot(w1)) == 119 and len(snapshot(w2)) == 2

        setattr(moved, status, closed)
        moved.Write()
        journal.ПодготовитьСклад(w2)
        last, = changes(w2, 2)
        assert last[:2] == (guid(c, moved.Ref), 3) and last[2] is None
        assert len(snapshot(w2)) == 1

        if companies:
            changed = docs[2].GetObject()
            changed.DataExchange.Load = True
            changed.Организация = companies[1]
            changed.Write()
            journal.ПодготовитьСклад(w1)
            entry, = changes(w1, cursor + 1)
            assert entry[0] == guid(c, changed.Ref) and entry[1] == cursor + 2
            assert entry[2].organizationId == guid(c, companies[1]) and not permitted(entry[2], rights)
            print("Native exact rules: 60/120 first-warehouse documents allowed; another warehouse denied; reassignment revoked", flush=True)

        journal.СократитьИсторию(w1, 2, datetime.now() + timedelta(days=1))
        assert journal.НижняяГраница(w1) == 2
        assert changes(w1, 0, 1)[0][1] == 3
        assert len(snapshot(w1)) == 119
        print("120 tasks, pages 50/50/20, stable empty poll, both sides of transfer, removal and expired cursor verified")
    finally:
        c.RollbackTransaction()
        for w in warehouses:
            assert counts(c, doc_name, wh, w) == 0
            assert w.GetObject() is None
            if journal is not None:
                assert journal.ПозицияСклада(w) == 0
        for company in companies:
            assert company.GetObject() is None
        print("Rollback verified; no fixture documents left", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant", choices=("ru", "en"))
    parser.add_argument("--sources-only", action="store_true")
    parser.add_argument("--locks-only", action="store_true")
    args = parser.parse_args()
    connection = os.environ.get("WAREHOUSE_TSD_TEST_CONNECTION")
    if not connection:
        parser.error("Set WAREHOUSE_TSD_TEST_CONNECTION to the dedicated test copy")
    if args.locks_only:
        concurrent_rollback(connection, args.variant)
    else:
        exercise(win32com.client.Dispatch("V83.COMConnector").Connect(connection), args.variant, args.sources_only)
