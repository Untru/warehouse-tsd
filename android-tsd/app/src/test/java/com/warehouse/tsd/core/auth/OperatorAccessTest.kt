package com.warehouse.tsd.core.auth

import com.warehouse.tsd.core.database.DocumentEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OperatorAccessTest {

    private fun doc(
        warehouseId: String = "WH-1",
        orgId: String? = "ORG-A",
        docType: String = "RECEIVING",
        assignedOperatorId: String? = null,
    ) = DocumentEntity(
        docId = "D1",
        docNumber = "001",
        docType = docType,
        status = "NEW",
        warehouseId = warehouseId,
        organizationId = orgId,
        assignedOperatorId = assignedOperatorId,
        counterpartyName = "Supplier",
    )

    @Test
    fun filtersByEmployeeWarehousesOrganizationsAndDocTypes() {
        val receiver = OperatorSession(
            operatorId = "OP-1",
            displayName = "Иван",
            role = "RECEIVER",
            accessToken = "tok",
            refreshToken = null,
            allowedWarehouses = listOf("WH-1"),
            allowedOrganizations = listOf("ORG-A"),
            allowedDocTypes = listOf("RECEIVING"),
        )
        assertTrue(receiver.canAccessDocument(doc("WH-1", "ORG-A", "RECEIVING")))
        assertFalse(receiver.canAccessDocument(doc("WH-2", "ORG-A", "RECEIVING")))
        assertFalse(receiver.canAccessDocument(doc("WH-1", "ORG-B", "RECEIVING")))
        assertFalse(receiver.canAccessDocument(doc("WH-1", "ORG-A", "SHIPPING")))
        assertFalse(receiver.canAccessDocument(doc("WH-1", "ORG-A", "RECEIVING", assignedOperatorId = "OP-2")))
        assertTrue(receiver.canAccessDocument(doc("WH-1", "ORG-A", "RECEIVING", assignedOperatorId = "OP-1")))
    }

    @Test
    fun adminAndEmptyListsAllowAllDocuments() {
        val unrestricted = OperatorSession(
            operatorId = "OP-2",
            displayName = "Старший",
            role = "SHIFT_LEAD",
            accessToken = "tok",
            refreshToken = null,
        )
        assertTrue(unrestricted.canAccessDocument(doc("WH-9", "ORG-Z", "SHIPPING", assignedOperatorId = "OP-1")))
    }
}
