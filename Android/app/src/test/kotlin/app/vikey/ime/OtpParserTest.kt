package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpParserTest {
    @Test fun vietnameseOtpUnaccented() {
        assertEquals("482913", OtpParser.extract("Ma OTP cua quy khach la 482913. Khong chia se ma nay cho bat ky ai."))
    }

    @Test fun bankAmountIgnoredPicksOtp() {
        assertEquals("123456", OtpParser.extract("Vietcombank: Ma xac thuc giao dich so tien 2,500,000 VND la 123456"))
    }

    @Test fun englishVerification4Digits() {
        assertEquals("7391", OtpParser.extract("Your verification code is 7391"))
    }

    @Test fun googleCodePrefix() {
        assertEquals("583920", OtpParser.extract("G-583920 is your Google verification code."))
    }

    @Test fun vietnameseShopeeAccented() {
        assertEquals("556677", OtpParser.extract("Mã xác nhận Shopee của bạn là 556677, hiệu lực trong 5 phút"))
    }

    @Test fun amountWithoutCommaSkippedByCurrency() {
        assertEquals("908172", OtpParser.extract("So tien 150000 VND. Ma OTP: 908172"))
    }

    @Test fun spacedSixDigitCode() {
        assertEquals("123456", OtpParser.extract("Ma OTP: 123 456"))
    }

    @Test fun promoKhuyenMaiDoesNotMatchMa() {
        assertNull(OtpParser.extract("Chương trình khuyến mãi: gọi 19001234 để nhận quà"))
    }

    @Test fun plainChatWithTimeReturnsNull() {
        assertNull(OtpParser.extract("Hen gap ban luc 1930 nhe"))
    }
}
