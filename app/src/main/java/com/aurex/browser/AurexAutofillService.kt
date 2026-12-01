package com.aurex.browser

import android.app.assist.AssistStructure
import android.os.Build
import android.os.CancellationSignal
import android.service.autofill.AutofillService
import android.service.autofill.Dataset
import android.service.autofill.FillCallback
import android.service.autofill.FillRequest
import android.service.autofill.FillResponse
import android.service.autofill.SaveCallback
import android.service.autofill.SaveInfo
import android.service.autofill.SaveRequest
import android.text.InputType
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import java.util.Locale

/**
 * Native Android Autofill Framework integration (Android 8.0+ / API 26+).
 * Supports 2-step logins (username-only & password-only screens), web domains, and native Android apps.
 */
@RequiresApi(Build.VERSION_CODES.O)
class AurexAutofillService : AutofillService() {

    private class ParsedForm {
        var webDomain: String = ""
        var pkgName: String = ""
        var usernameId: AutofillId? = null
        var passwordId: AutofillId? = null
        var usernameVal: String = ""
        var passwordVal: String = ""
    }

    override fun onFillRequest(
        request: FillRequest,
        cancellationSignal: CancellationSignal,
        callback: FillCallback
    ) {
        if (!PasswordVault.autofillEnabled(this)) {
            callback.onSuccess(null)
            return
        }
        val structure = request.fillContexts.lastOrNull()?.structure
        if (structure == null) {
            callback.onSuccess(null)
            return
        }
        val form = parse(structure)
        val pwId = form.passwordId
        val userId = form.usernameId
        if (pwId == null && userId == null) {
            callback.onSuccess(null)
            return
        }

        val matches = when {
            form.webDomain.isNotBlank() -> PasswordVault.forHost(this, form.webDomain)
            form.pkgName.isNotBlank() -> PasswordVault.forAppPackage(this, form.pkgName)
            else -> emptyList()
        }
        val respBuilder = FillResponse.Builder()

        var added = 0
        for (cred in matches.take(8)) {
            val hasFillable = (pwId != null && cred.password.isNotBlank()) ||
                (userId != null && cred.username.isNotBlank())
            if (!hasFillable) continue
            val label = buildString {
                append(cred.username.ifBlank { cred.host })
                if (cred.username.isNotBlank()) append(" · ").append(cred.host)
            }
            val rv = RemoteViews(packageName, android.R.layout.simple_list_item_1).apply {
                setTextViewText(android.R.id.text1, "Aurex · $label")
            }
            @Suppress("DEPRECATION")
            val ds = Dataset.Builder(rv)
            if (userId != null && cred.username.isNotBlank()) {
                ds.setValue(userId, AutofillValue.forText(cred.username))
            }
            if (pwId != null && cred.password.isNotBlank()) {
                ds.setValue(pwId, AutofillValue.forText(cred.password))
            }
            respBuilder.addDataset(ds.build())
            added++
        }

        val saveAllowed = PasswordVault.saveEnabled(this) && pwId != null
        if (saveAllowed) {
            val saveIds = listOfNotNull(userId, pwId).toTypedArray()
            val saveType = SaveInfo.SAVE_DATA_TYPE_PASSWORD or
                (if (userId != null) SaveInfo.SAVE_DATA_TYPE_USERNAME else 0)
            val saveBuilder = SaveInfo.Builder(saveType, saveIds)
                .setFlags(SaveInfo.FLAG_SAVE_ON_ALL_VIEWS_INVISIBLE)
            respBuilder.setSaveInfo(saveBuilder.build())
        }

        callback.onSuccess(if (added > 0 || saveAllowed) respBuilder.build() else null)
    }

    override fun onSaveRequest(request: SaveRequest, callback: SaveCallback) {
        if (!PasswordVault.saveEnabled(this)) {
            callback.onSuccess()
            return
        }
        val structure = request.fillContexts.lastOrNull()?.structure
        if (structure != null) {
            val form = parse(structure)
            val domain = form.webDomain.ifBlank { form.pkgName }
            if (domain.isNotBlank() && form.passwordVal.isNotBlank()) {
                val url = if (form.webDomain.isNotBlank()) "https://${form.webDomain}" else "https://$domain"
                PasswordVault.upsert(this, domain, url, form.usernameVal, form.passwordVal)
            }
        }
        callback.onSuccess()
    }

    private fun parse(structure: AssistStructure): ParsedForm {
        val out = ParsedForm()
        out.pkgName = structure.activityComponent?.packageName.orEmpty()
        for (i in 0 until structure.windowNodeCount) {
            val root = structure.getWindowNodeAt(i).rootViewNode ?: continue
            traverse(root, out)
        }
        return out
    }

    private fun traverse(node: AssistStructure.ViewNode, out: ParsedForm) {
        node.webDomain?.takeIf { it.isNotBlank() }?.let { if (out.webDomain.isEmpty()) out.webDomain = it }
        val afId = node.autofillId
        if (afId != null) {
            val hints = node.autofillHints.orEmpty().map { it.lowercase(Locale.US) }
            val textHint = ((node.hint.orEmpty()) + " " + (node.idEntry.orEmpty()) + " " + (node.contentDescription?.toString().orEmpty())).lowercase(Locale.US)
            val htmlAttrs = node.htmlInfo?.attributes.orEmpty()
            val htmlType = htmlAttrs.firstOrNull { it.first.equals("type", true) }?.second?.lowercase(Locale.US).orEmpty()
            val htmlAc = htmlAttrs.firstOrNull { it.first.equals("autocomplete", true) }?.second?.lowercase(Locale.US).orEmpty()
            val inputType = node.inputType
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            val isPasswordType = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
            val isPassword = isPasswordType ||
                htmlType == "password" ||
                htmlAc.contains("password") ||
                hints.any { it.contains("password") }
            val isUsername = !isPassword && (
                htmlType == "email" ||
                    htmlAc == "username" || htmlAc == "email" ||
                    hints.any { it == View.AUTOFILL_HINT_USERNAME || it == View.AUTOFILL_HINT_EMAIL_ADDRESS || it.contains("email") || it.contains("user") } ||
                    variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                    (inputType != 0 && (textHint.contains("email") || textHint.contains("user") || textHint.contains("login") || textHint.contains("phone")))
                )
            val valueStr = node.autofillValue?.takeIf { it.isText }?.textValue?.toString().orEmpty()
            if (isPassword && out.passwordId == null) {
                out.passwordId = afId
                if (valueStr.isNotEmpty()) out.passwordVal = valueStr
            } else if (isUsername && out.usernameId == null) {
                out.usernameId = afId
                if (valueStr.isNotEmpty()) out.usernameVal = valueStr
            }
        }
        for (i in 0 until node.childCount) {
            node.getChildAt(i)?.let { traverse(it, out) }
        }
    }
}
