package uz.ekranoquvchi.mvp.ui

import android.app.Activity
import android.content.Context
import android.widget.Toast
import uz.ekranoquvchi.mvp.R
import uz.ekranoquvchi.mvp.ReaderService
import uz.ekranoquvchi.mvp.core.CompanionSpeaker
import uz.ekranoquvchi.mvp.core.TalkBackMode
import uz.ekranoquvchi.mvp.diag.swallowed
import uz.ekranoquvchi.mvp.util.SystemUtil

/**
 * "TalkBack + O'zbegim ovozi" tartibini bitta tugma bilan yoqish va qaytarish (bosh ekran va nutq dvigateli sozlamalari uchun).
 * Tugma matni holatni aytadi: TalkBack yoqiq bo'lsa, bosilganda uni o'chirib, O'zbegimning o'z ekran o'quvchisiga qaytariladi.
 * Haqiqiy ish `core/TalkBackMode`da. Natija ekranda va (O'zbegim xizmati yoqiq bo'lsa) ovoz bilan aytiladi.
 */
object TalkBackUi {
    private const val GOOGLE_TALKBACK = "com.google.android.marvin.talkback"

    /** Play do'koni ilovasi bo'lmasa: TalkBack F-Droid'da yo'q, shuning uchun Play veb-sahifasi ochiladi. */
    private const val PLAY_WEB_TALKBACK = "https://play.google.com/store/apps/details?id=com.google.android.marvin.talkback"

    fun isOn(c: Context): Boolean = TalkBackMode.isEnabled(c)

    fun buttonText(c: Context): String = c.getString(if (isOn(c)) R.string.tkm_btn_disable else R.string.tkm_btn_enable)

    fun statusText(c: Context): String = c.getString(
        when {
            TalkBackMode.installed(c) == null -> R.string.tkm_status_none
            isOn(c) -> R.string.tkm_status_on
            else -> R.string.tkm_status_off
        },
    )

    /**
     * Tugma bosildi: TalkBack yoqiq bo'lsa o'chiriladi, aks holda yoqiladi. O'zbegim ekran o'quvchi xizmati yoqilmagan bo'lsa,
     * TalkBack o'chirilmaydi (telefon butunlay jim qolmasligi uchun). onChanged: holat o'zgargan bo'lishi mumkin (asosiy oqimda).
     */
    fun press(activity: Activity, onChanged: () -> Unit) {
        val turningOff = isOn(activity)
        val result = if (turningOff) TalkBackMode.disable(activity) else TalkBackMode.enable(activity)
        val msg = when (result) {
            TalkBackMode.Outcome.ALREADY -> if (turningOff) R.string.tkm_msg_disabled else R.string.tkm_msg_already
            TalkBackMode.Outcome.DIRECT -> if (turningOff) R.string.tkm_msg_disabled else R.string.tkm_msg_enabled
            TalkBackMode.Outcome.OPENED_SETTINGS -> if (turningOff) R.string.tkm_msg_opened_off else R.string.tkm_msg_opened
            TalkBackMode.Outcome.NOT_INSTALLED -> R.string.tkm_msg_not_installed
            TalkBackMode.Outcome.NEED_OWN_READER -> R.string.tkm_msg_need_own_reader
            TalkBackMode.Outcome.FAILED -> R.string.tkm_msg_failed
        }
        tell(activity, msg)
        if (result == TalkBackMode.Outcome.NOT_INSTALLED) SystemUtil.openStorePage(activity, GOOGLE_TALKBACK, webFallback = PLAY_WEB_TALKBACK)
        onChanged()
    }

    /**
     * Xabar ekranda va ovoz bilan aytiladi. O'zbegim ekran o'quvchi xizmati ishlayotgan bo'lsa, u aytadi; ishlamasa (masalan,
     * TalkBack bilan O'zbegim ovozi tartibi) matn to'g'ridan-to'g'ri nutq dvigateli orqali aytiladi: ko'rmaydigan foydalanuvchi
     * faqat qisqa Toast'ga umid qilib qolmasin.
     */
    private fun tell(c: Context, res: Int) {
        val text = c.getString(res)
        Toast.makeText(c, text, Toast.LENGTH_LONG).show()
        try {
            val svc = ReaderService.instance
            if (svc != null) svc.announce(text) else CompanionSpeaker.say(c.applicationContext, text, false)
        } catch (ex: Throwable) {
            swallowed("TalkBackUi.tell", ex)
        }
    }
}
