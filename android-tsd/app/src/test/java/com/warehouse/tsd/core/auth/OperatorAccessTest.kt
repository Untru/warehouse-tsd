package com.warehouse.tsd.core.auth

import com.warehouse.tsd.core.database.DocumentEntity
import com.warehouse.tsd.core.network.OperatorAccessRule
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
    fun accessMustMatchWithinOneRule() {
        val receiving = OperatorAccessRule(listOf("RECEIVING"), listOf("W1", "W3"), listOf("A"), false, false)
        val shipping = OperatorAccessRule(listOf("SHIPPING"), listOf("W2"), listOf("B", "C"), false, false)
        val session = OperatorSession("u", "User", "RECEIVER", null, null, accessRules = listOf(receiving, shipping))
        assertTrue(session.canAccessDocument(doc("W3", "A", "RECEIVING")))
        assertTrue(session.canAccessDocument(doc("W2", "C", "SHIPPING")))
        assertFalse(session.canAccessDocument(doc("W1", "C", "RECEIVING")))
        assertFalse(session.canAccessDocument(doc("W2", "B", "RECEIVING")))
        assertFalse(session.canAccessDocument(doc("W1", null, "RECEIVING")))
        assertFalse(session.copy(accessRules = emptyList()).canAccessDocument(doc()))
        val restricted = receiving.copy(operations = listOf("FREE_OPS"))
        assertFalse(session.copy(accessRules = listOf(restricted)).canAccessFreeOps("W1"))
        assertTrue(session.copy(accessRules = listOf(restricted.copy(allOrganizations = true))).canAccessFreeOps("W1"))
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
