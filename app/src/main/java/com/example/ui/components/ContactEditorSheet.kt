package com.example.ui.components

import com.example.ui.theme.carbonWell
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import com.example.ui.theme.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import com.example.ui.components.CarbonTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.PinnedContact
import com.example.whatsapp.PhoneNumberUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactEditorSheet(
  initialContact: PinnedContact?,
  onDismiss: () -> Unit,
  onSaveContact: (name: String, phone: String) -> Unit,
) {
  val context = LocalContext.current
  val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

  var name by remember(initialContact) { mutableStateOf(initialContact?.displayName.orEmpty()) }
  var phone by remember(initialContact) { mutableStateOf(initialContact?.phoneNumber.orEmpty()) }
  var pickerNotice by remember { mutableStateOf<String?>(null) }

  val contactPickerLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
      if (result.resultCode == Activity.RESULT_OK) {
        val uri = result.data?.data
        if (uri != null) {
          val picked = readPickedPhoneContact(context, uri)
          if (picked != null) {
            name = picked.first
            phone = picked.second
            pickerNotice = null
          } else {
            pickerNotice = "Could not read phone number from selected contact."
          }
        }
      }
    }

  val isPhoneValid = PhoneNumberUtils.isValidPhoneNumber(phone)
  val jidPreview = PhoneNumberUtils.toWhatsAppJid(phone)

  // 1.81.0 (Carbon 3.0): Carbon's sheet, its fields, its secondary and primary actions.
  com.example.ui.theme.CarbonSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .padding(horizontal = 24.dp)
          .padding(bottom = 24.dp)
          .navigationBarsPadding(),
      verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
      Text(
        text = "Pinned WhatsApp Contact",
        style = com.example.ui.theme.InstoCarbon.editorial(24f),
        color = MaterialTheme.colorScheme.onSurface,
      )

      Text(
        text =
          "Elegí el contacto que Insto abre con un toque y al que manda audios al mantener presionado. Incluí el código de país (por ejemplo, +54, +1, +34).",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      OutlinedButton(
        onClick = {
          val pickIntent =
            Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)
          runCatching { contactPickerLauncher.launch(pickIntent) }
            .onFailure {
              pickerNotice = "No contacts app available. Enter the number manually below."
            }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pick_from_contacts_button"),
      ) {
        Icon(Icons.Filled.Contacts, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(modifier = Modifier.width(10.dp))
        Text("Pick from Phone Contacts")
      }

      if (pickerNotice != null) {
        Text(
          text = pickerNotice.orEmpty(),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.error,
        )
      }

      CarbonTextField(
        value = name,
        onValueChange = { name = it },
        label = { Text("Contact Name") },
        placeholder = { Text("e.g. Mom, Alex") },
        leadingIcon = { Icon(Icons.Filled.Person, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
        modifier = Modifier.fillMaxWidth().testTag("contact_name_input"),
      )

      CarbonTextField(
        value = phone,
        onValueChange = { phone = it },
        label = { Text("WhatsApp Phone Number") },
        placeholder = { Text("+1 555 019 2834") },
        leadingIcon = { Icon(Icons.Filled.Phone, contentDescription = null) },
        singleLine = true,
        isError = phone.isNotBlank() && !isPhoneValid,
        supportingText = {
          if (phone.isNotBlank() && !isPhoneValid) {
            Text("Enter 6–15 digits including country code")
          } else if (jidPreview != null) {
            Text("Target JID: $jidPreview", style = MaterialTheme.typography.labelSmall)
          }
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
        modifier = Modifier.fillMaxWidth().testTag("contact_phone_input"),
      )

      if (jidPreview != null) {
        run {
          Row(
            modifier = Modifier.fillMaxWidth().carbonWell(com.example.ui.theme.InstoCarbon.compact).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Text(
              text = "Chat route: wa.me/${PhoneNumberUtils.normalizeDigits(phone)}",
              style = com.example.ui.theme.InstoCarbon.datum(),
              color = com.example.ui.theme.InstoCarbon.Content.secondary,
            )
          }
        }
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        OutlinedButton(
          onClick = onDismiss,
          modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("cancel_contact_button"),
        ) {
          Text("Cancel")
        }

        Button(
          onClick = { onSaveContact(name.ifBlank { phone }, phone) },
          enabled = isPhoneValid,
          modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("save_contact_button"),
        ) {
          Text("Save Contact")
        }
      }
    }
  }
}

private fun readPickedPhoneContact(context: Context, uri: Uri): Pair<String, String>? {
  val projection =
    arrayOf(
      ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
      ContactsContract.CommonDataKinds.Phone.NUMBER,
      ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
    )
  return runCatching {
      context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
          val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
          val displayName = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
          val saved = if (numIdx >= 0) cursor.getString(numIdx).orEmpty() else ""
          val normalizedIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER)
          // A new choice is for WhatsApp: international form (1.38.1). The field shows it before saving; contacts
          // saved earlier are never rewritten.
          val number = if (saved.isBlank()) saved
            else com.example.phone.ContactNumbers.forWhatsApp(context, saved, if (normalizedIdx >= 0) cursor.getString(normalizedIdx) else null)
          if (number.isNotBlank()) displayName.ifBlank { number } to number else null
        } else {
          null
        }
      }
    }
    .getOrNull()
}
