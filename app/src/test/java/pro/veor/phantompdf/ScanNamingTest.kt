package pro.veor.phantompdf

import org.junit.Assert.*
import org.junit.Test

class ScanNamingTest {
    @Test fun recognizesPassportWithoutPersonalInformation() {
        assertEquals("Паспорт",scanDocumentType("РОССИЙСКАЯ ФЕДЕРАЦИЯ\nФамилия Иванов\n123456"))
    }
    @Test fun receiptDoesNotBecomeTaxCertificate() {
        assertEquals("Чек",scanDocumentType("КАССОВЫЙ ЧЕК\nИНН 1234567890"))
    }
    @Test fun recognizesSnilsAndContract() {
        assertEquals("СНИЛС",scanDocumentType("Страховой номер индивидуального лицевого счёта"))
        assertEquals("Договор",scanDocumentType("ДОГОВОР № 42"))
    }
    @Test fun unknownPersonalNameIsNotAFileTitle() {
        assertNull(scanDocumentType("Инна Иванова 123456789"))
    }
}
