package pro.veor.phantompdf

import java.net.URI

/** Only the signed PDF app's exact legacy path or versioned Release asset. */
internal object PdfApkRoute {
    const val BASE = "https://raw.githubusercontent.com/georg1995105-hash/PhantomPDF/main/"
    const val MAX = 2_000_000_000L
    const val RAW_MAX = 104_857_600L
    private val version = Regex("[0-9]+[.][0-9]+[.][0-9]+")
    fun raw(name:String) = BASE+"releases/Phantom-PDF-"+name+".apk"
    fun asset(name:String) = "https://github.com/georg1995105-hash/PhantomPDF/releases/download/v"+name+"/Phantom-PDF-"+name+".apk"
    fun accepts(name:String,url:String,size:Long):Boolean =
        version.matches(name) && size in 1..MAX && ((url==raw(name)&&size<=RAW_MAX)||url==asset(name))
    fun canStage(free:Long,size:Long,copies:Int):Boolean =
        size in 1..MAX && copies in 1..2 && free>=size*copies+64L*1024*1024
    fun acceptsAssetRedirect(value:String):Boolean = runCatching {
        val u=URI(value)
        u.scheme=="https" && u.host=="release-assets.githubusercontent.com" && u.port==-1 &&
            u.rawUserInfo==null && u.rawFragment==null && u.rawPath.matches(
                Regex("/github-production-release-asset/1481197120/[a-zA-Z0-9_-]+"))
    }.getOrDefault(false)
}
