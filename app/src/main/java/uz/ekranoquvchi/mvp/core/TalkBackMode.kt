package uz.ekranoquvchi.mvp.core

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import uz.ekranoquvchi.mvp.diag.swallowed
import uz.ekranoquvchi.mvp.tts.TtsDefaultEngine
import uz.ekranoquvchi.mvp.util.Prefs
import uz.ekranoquvchi.mvp.util.SystemUtil

/**
 * "TalkBack + O'zbegim ovozi" tartibi (tavsiya etiladigan, boshqaruv eng ishonchli tartib).
 *
 * Bu tartibda ishoralar, fokus va tugmalarni bosishni tizimning o'z ekran o'quvchisi (TalkBack) bajaradi: u Android bilan
 * bir xil qatlamda ishlaydi va hamma ilovada sinab ko'rilgan. O'zbegim esa tizimning "Afzal ko'rilgan mexanizm"i sifatida
 * ovoz beradi (OzbegimTtsService: o'zbekcha matn qoidalari, raqamlar so'zda, RHVoice). O'zbegim ekran o'quvchi xizmati
 * TalkBack yoqilganda o'zi kutish rejimiga o'tadi (ReaderService.enterStandby), vaqt, batareya va tovush signallari davom etadi;
 * TalkBack o'chirilsa, u o'zi qaytadi. Ikkita ekran o'quvchi bir vaqtda ishoralarni ushlamaydi.
 *
 * Bu obyekt shu tartibga o'tishning TalkBack tomonini bitta tugmaga keltiradi:
 *  - WRITE_SECURE_SETTINGS berilgan bo'lsa (adb shell pm grant ...: dvigatelni tanlash tugmasi ham shuni ishlatadi),
 *    TalkBack sozlamalardagi yoqilgan xizmatlar qatoriga qo'shiladi, boshqa xizmatlarga tegilmaydi;
 *  - berilmagan bo'lsa, "Maxsus imkoniyatlar" sozlamalari ochiladi va foydalanuvchi TalkBack'ni o'zi yoqadi;
 *  - TalkBack o'rnatilmagan bo'lsa, o'rnatish kerakligi aytiladi (Google'ning "Android Accessibility Suite" ilovasi).
 * Qaytish (TalkBack'ni o'chirish) faqat O'zbegim ekran o'quvchi xizmati yoqiq bo'lsa bajariladi: aks holda telefon butunlay
 * jim qolib, ko'rmaydigan foydalanuvchi uni boshqara olmay qolardi.
 */
object TalkBackMode {
    enum class Outcome { ALREADY, DIRECT, OPENED_SETTINGS, NOT_INSTALLED, NEED_OWN_READER, FAILED }

    private const val GOOGLE_TALKBACK = "com.google.android.marvin.talkback"

    /**
     * Telefonda o'rnatilgan TalkBack (yoki unga o'xshash ma'lum ekran o'quvchi) xizmati. Bir nechta bo'lsa: avval sozlamalarda
     * hozir yoqilgani (shunda holat va tugma haqiqiy ishlayotgan o'quvchiga tegishli bo'ladi, Samsung Voice Assistant yoqiq,
     * Google TalkBack o'chiq bo'lganda ikkinchisi qo'shilib ketmaydi), keyin Google'nikiga, keyin birinchi topilganiga ustunlik
     * beriladi. Yo'q bo'lsa null.
     */
    fun installed(ctx: Context): ComponentName? {
        try {
            val am = ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager ?: return null
            val list: List<AccessibilityServiceInfo> = am.installedAccessibilityServiceList ?: return null
            val enabled = enabledList(ctx)
            var google: ComponentName? = null
            var firstEnabled: ComponentName? = null
            var first: ComponentName? = null
            for (info in list) {
                val si = info.resolveInfo?.serviceInfo ?: continue
                if (si.packageName == ctx.packageName) continue
                if (!ReaderRules.isKnownReader(si.packageName, si.name)) continue
                val comp = ComponentName(si.packageName, si.name)
                if (firstEnabled == null && enabled.any { it == comp }) firstEnabled = comp
                if (google == null && si.packageName == GOOGLE_TALKBACK) google = comp
                if (first == null) first = comp
            }
            return firstEnabled ?: google ?: first
        } catch (ex: Throwable) {
            swallowed("TalkBackMode.installed", ex)
            return null
        }
    }

    /** Sozlamalardagi "yoqilgan xizmatlar" ro'yxati (komponent nomlari). O'qib bo'lmasa bo'sh ro'yxat. */
    private fun enabledList(ctx: Context): List<ComponentName> {
        val out = ArrayList<ComponentName>()
        try {
            val raw = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            if (!raw.isNullOrBlank()) {
                for (part in raw.split(':')) {
                    val c = ComponentName.unflattenFromString(part.trim()) ?: continue
                    out.add(c)
                }
            }
        } catch (ex: Throwable) {
            swallowed("TalkBackMode.enabledList", ex)
        }
        return out
    }

    /**
     * Tizimning umumiy "maxsus imkoniyatlar yoqilgan" bayrog'i (ACCESSIBILITY_ENABLED). Tezkor yoqish/o'chirish yoki ba'zi
     * ishlab chiqaruvchilar uni 0 qilsa, xizmatlar ro'yxati qolsa ham hech qanday ekran o'quvchi ishlamaydi. O'qib bo'lmasa
     * true: tekshiruv holatni noto'g'ri "o'chiq" ko'rsatmasin.
     */
    private fun globalEnabled(ctx: Context): Boolean = try {
        Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1) != 0
    } catch (ex: Throwable) {
        swallowed("TalkBackMode.globalEnabled", ex)
        true
    }

    /** TalkBack hozir ishlayaptimi: sozlamalardagi yoqilgan xizmatlar ro'yxatida bor va umumiy bayroq yoqiq. Telefonda yo'q bo'lsa false. */
    fun isEnabled(ctx: Context): Boolean {
        val comp = installed(ctx) ?: return false
        return enabledList(ctx).any { it == comp } && globalEnabled(ctx)
    }

    /** TalkBack'ni yoqadi (yuqoridagi izohga qarang). Natija foydalanuvchiga aytiladi. */
    fun enable(ctx: Context): Outcome {
        val comp = installed(ctx) ?: return Outcome.NOT_INSTALLED
        // Ikki ekran o'quvchi birga ishlab, ishora va fokusni talashmasligi uchun O'zbegim kutish rejimiga o'tishi shart
        ensureYield(ctx)
        val listed = enabledList(ctx).any { it == comp }
        if (listed && globalEnabled(ctx)) return Outcome.ALREADY
        // Ro'yxatda bor, lekin umumiy bayroq o'chiq bo'lsa ham shu yozuv uni yoqadi (writeEnabled ACCESSIBILITY_ENABLED=1 qo'yadi)
        if (TtsDefaultEngine.canWriteDirectly(ctx) && writeEnabled(ctx, comp, true)) return Outcome.DIRECT
        return if (openAccessibilitySettings(ctx)) Outcome.OPENED_SETTINGS else Outcome.FAILED
    }

    /**
     * "Boshqa ekran o'quvchi yoqilganda kutish" o'chirilgan bo'lsa, qayta yoqiladi: aks holda O'zbegim va TalkBack birga ishlab,
     * ikkalasi ham ishora va fokusni olishga urinadi va telefonni boshqarib bo'lmay qoladi.
     */
    private fun ensureYield(ctx: Context) {
        try {
            if (!Prefs.yieldToOtherReaders(ctx)) Prefs.get(ctx).edit().putBoolean(Prefs.YIELD_OTHER, true).apply()
        } catch (ex: Throwable) {
            swallowed("TalkBackMode.ensureYield", ex)
        }
    }

    /**
     * TalkBack'ni o'chiradi (O'zbegimning o'z ekran o'quvchisiga qaytish). Faqat O'zbegim ekran o'quvchi xizmati yoqiq bo'lsa:
     * aks holda NEED_OWN_READER, hech narsa o'zgarmaydi.
     */
    fun disable(ctx: Context): Outcome {
        val comp = installed(ctx) ?: return Outcome.NOT_INSTALLED
        if (!SystemUtil.isServiceEnabled(ctx)) return Outcome.NEED_OWN_READER
        if (enabledList(ctx).none { it == comp }) return Outcome.ALREADY
        if (TtsDefaultEngine.canWriteDirectly(ctx) && writeEnabled(ctx, comp, false)) return Outcome.DIRECT
        return if (openAccessibilitySettings(ctx)) Outcome.OPENED_SETTINGS else Outcome.FAILED
    }

    /**
     * Yoqilgan xizmatlar qatorida faqat shu komponentni qo'shadi yoki olib tashlaydi; qolgan xizmatlar o'zgarishsiz qoladi.
     * Natija sozlamadan qayta o'qib tekshiriladi.
     */
    private fun writeEnabled(ctx: Context, comp: ComponentName, on: Boolean): Boolean {
        return try {
            val cr = ctx.contentResolver
            val raw = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val parts = raw.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            val kept = parts.filter { ComponentName.unflattenFromString(it) != comp }
            val next = if (on) kept + comp.flattenToString() else kept
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next.joinToString(":"))
            // Yoqilganda umumiy bayroq 1; o'chirilgach ro'yxat bo'sh qolsa, bayroq ham 0 (nomuvofiq holat qolmasin)
            if (on) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            else if (next.isEmpty()) Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            val now = enabledList(ctx).any { it == comp }
            now == on
        } catch (ex: Throwable) {
            swallowed("TalkBackMode.writeEnabled", ex)
            false
        }
    }

    private fun openAccessibilitySettings(ctx: Context): Boolean = try {
        ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (ex: Throwable) {
        swallowed("TalkBackMode.openAccessibilitySettings", ex)
        false
    }
}
