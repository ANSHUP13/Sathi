package com.saathi.app.feature.contacts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.saathi.app.feature.auth.normalizeIdentifierInput

@Composable
fun AddCareContactDialog(
    isSaving: Boolean,
    initialName: String = "",
    initialRelationship: String = "",
    initialPhone: String = "",
    initialIsPrimary: Boolean = false,
    isEditing: Boolean = false,
    onDismiss: () -> Unit,
    onSave: (name: String, relationship: String, phoneE164: String, isPrimary: Boolean) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var relationship by remember(initialRelationship) { mutableStateOf(initialRelationship) }
    var phone by remember(initialPhone) { mutableStateOf(initialPhone) }
    var isPrimary by remember(initialIsPrimary) { mutableStateOf(initialIsPrimary) }
    var errorText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isSaving) onDismiss() },
        title = {
            Text(
                if (isEditing) "Edit Emergency Contact" else "Add Emergency Contact",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        errorText = null
                    },
                    label = { Text("Contact Name *") },
                    placeholder = { Text("e.g. Priya Pandey") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = relationship,
                    onValueChange = {
                        relationship = it
                        errorText = null
                    },
                    label = { Text("Relationship *") },
                    placeholder = { Text("e.g. Daughter, Doctor, Neighbor") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = {
                        phone = it
                        errorText = null
                    },
                    label = { Text("Phone Number *") },
                    placeholder = { Text("10-digit mobile or +91...") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Set as Primary Contact", style = MaterialTheme.typography.bodyLarge)
                    Switch(checked = isPrimary, onCheckedChange = { isPrimary = it })
                }
                errorText?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val normalizedPhone = normalizeIdentifierInput(phone)
                    if (name.trim().isBlank() || relationship.trim().isBlank()) {
                        errorText = "Enter contact name and relationship."
                        return@Button
                    }
                    if (!normalizedPhone.startsWith("+") || normalizedPhone.length < 10) {
                        errorText = "Enter a valid 10-digit phone number or +country code."
                        return@Button
                    }
                    onSave(name.trim(), relationship.trim(), normalizedPhone, isPrimary)
                },
                enabled = !isSaving,
            ) {
                Text(if (isSaving) "Saving..." else if (isEditing) "Update Contact" else "Save Contact")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSaving) {
                Text("Cancel")
            }
        },
    )
}
