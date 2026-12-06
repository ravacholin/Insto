package com.example.phone

import android.content.Context
import android.telephony.TelephonyManager
import com.example.whatsapp.WhatsAppNumbers
import java.util.Locale

/** The Android side of [WhatsAppNumbers]: the contact's own E.164 and the country of the SIM, the network or the locale. */
object ContactNumbers {
  fun region(context: Context): String? {
    val telephony = runCatching { context.getSystemService(TelephonyManager::class.java) }.getOrNull()
    return listOfNotNull(
      runCatching { telephony?.simCountryIso }.getOrNull(),
      runCatching { telephony?.networkCountryIso }.getOrNull(),
      Locale.getDefault().country,
    ).firstOrNull { it.length == 2 }?.uppercase(Locale.ROOT)
  }

  /** The number WhatsApp needs for a newly chosen contact, or the saved one when it cannot be told safely. */
  fun forWhatsApp(context: Context, raw: String, normalized: String?): String =
    WhatsAppNumbers.international(raw, normalized, region(context)) { number, country ->
      android.telephony.PhoneNumberUtils.formatNumberToE164(number, country)
    } ?: raw
}
