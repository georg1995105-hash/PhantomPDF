package pro.veor.phantompdf

import java.util.Locale

/** Classify document type, not a person's name or an identifying number. */
internal fun scanDocumentType(text:String):String? {
    val s=" "+text.lowercase(Locale.ROOT).replace('ё','е')
        .map { if(it.isLetterOrDigit())it else ' ' }.joinToString("")
        .replace(Regex(" +")," ").trim()+" "
    fun has(vararg words:String)=words.any{s.contains(" "+it+" ")}
    return when {
        has("свидетельство о рождении","birth certificate")->"Свидетельство о рождении"
        has("водительское удостоверение","driver license","driving licence")->"Водительское удостоверение"
        has("паспорт","passport","российская федерация") && has("паспорт","passport","фамилия","surname")->"Паспорт"
        has("снилс","страховой номер индивидуального лицевого счета","адис рег")->"СНИЛС"
        has("полис обязательного медицинского страхования","полис омс")->"Полис ОМС"
        has("кассовый чек","фискальный признак","receipt")->"Чек"
        has("договор","contract","agreement")->"Договор"
        has("счет фактура","invoice","счет на оплату")->"Счёт"
        has("заявление","application form")->"Заявление"
        has("справка","certificate")->"Справка"
        has("идентификационный номер налогоплательщика","свидетельство о постановке на учет")->"ИНН"
        has("свидетельство")->"Свидетельство"
        has("квитанция")->"Квитанция"
        else->null
    }
}
