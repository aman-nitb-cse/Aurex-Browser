package com.aurex.browser

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SavedCredential(
    val id: String,
    val host: String,
    val url: String,
    val username: String,
    val password: String,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class PasswordStrength(
    val score: Int,       // 0 = Very Weak, 1 = Weak, 2 = Fair, 3 = Strong, 4 = Very Strong
    val label: String,
    val hint: String
)

data class PendingPasswordPrompt(
    val tabId: Int,
    val host: String,
    val url: String,
    val username: String,
    val password: String,
    val isUpdate: Boolean
)

data class AutofillBannerState(
    val tabId: Int,
    val host: String,
    val isNewPassword: Boolean,
    val matches: List<SavedCredential>,
    val focusKind: Int = 1 // 0 = username/email field, 1 = password field, 2 = new/signup password
)

/**
 * Local-only Android Keystore AES-256-GCM encrypted password vault for Aurex Browser.
 *
 * Security guarantees:
 *  - All credentials are encrypted on-device with a hardware-backed Android Keystore AES-256-GCM key
 *    and a fresh random 12-byte IV on every write (`filesDir/aurex_vault.bin`).
 *  - `android:allowBackup="false"` keeps the encrypted vault off cloud backups.
 *  - Zero automatic network transmission: the optional breach check only runs on explicit user tap
 *    and sends only the first 5 hex characters of SHA-1 (Have I Been Pwned k-anonymity protocol).
 */
internal object PasswordVault {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "aurex_pass_vault_v1"
    private const val VAULT_FILE = "aurex_vault.bin"
    private const val VAULT_VERSION: Byte = 1
    private const val GCM_IV_LEN = 12
    private const val GCM_TAG_BITS = 128

    private val main = Handler(Looper.getMainLooper())
    private val rng = SecureRandom()
    private var cached: List<SavedCredential>? = null

    /** Reactive Compose version counter — bumps whenever vault entries or preferences change. */
    var version by mutableIntStateOf(0)
        private set

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("liquid", Context.MODE_PRIVATE)
    private fun vaultFile(ctx: Context) = File(ctx.applicationContext.filesDir, VAULT_FILE)

    private fun bump() {
        if (Looper.myLooper() == Looper.getMainLooper()) version++
        else main.post { version++ }
    }

    // ── Preferences ──────────────────────────────────────────────────────────

    fun saveEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("pwSaveEnabled", true)
    fun setSaveEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("pwSaveEnabled", on).apply()
        bump()
    }

    fun autofillEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("pwAutofillEnabled", true)
    fun setAutofillEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("pwAutofillEnabled", on).apply()
        bump()
    }

    fun bioForAutofill(ctx: Context): Boolean = sp(ctx).getBoolean("pwBioAutofill", true)
    fun setBioForAutofill(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("pwBioAutofill", on).apply()
        bump()
    }

    fun neverSaveHosts(ctx: Context): Set<String> =
        sp(ctx).getStringSet("pwNeverHosts", emptySet()).orEmpty().toSet()

    fun addNeverSaveHost(ctx: Context, host: String) {
        val h = canonicalHost(host)
        if (h.isEmpty()) return
        val next = neverSaveHosts(ctx) + h
        sp(ctx).edit().putStringSet("pwNeverHosts", next).apply()
        bump()
    }

    fun clearNeverSaveHosts(ctx: Context) {
        sp(ctx).edit().remove("pwNeverHosts").apply()
        bump()
    }

    fun canonicalHost(raw: String?): String {
        val t = raw.orEmpty().trim()
        if (t.isEmpty()) return ""
        val h = if (t.contains("://")) hostOf(t) else t.substringBefore('/').substringBefore(':')
        return h.lowercase(Locale.US).removePrefix("www.").removePrefix("m.").trim('.')
    }

    // ── Android Keystore AES-256-GCM ─────────────────────────────────────────

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        kg.init(spec)
        return kg.generateKey()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain)
        val out = ByteArray(1 + iv.size + ct.size)
        out[0] = VAULT_VERSION
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(ct, 0, out, 1 + iv.size, ct.size)
        return out
    }

    private fun decrypt(blob: ByteArray): ByteArray? {
        if (blob.size <= 1 + GCM_IV_LEN + 16 || blob[0] != VAULT_VERSION) return null
        val iv = blob.copyOfRange(1, 1 + GCM_IV_LEN)
        val ct = blob.copyOfRange(1 + GCM_IV_LEN, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(ct)
    }

    // ── CRUD ─────────────────────────────────────────────────────────────────

    @Synchronized
    fun all(ctx: Context): List<SavedCredential> {
        cached?.let { return it }
        val f = vaultFile(ctx)
        if (!f.isFile || f.length() == 0L) {
            cached = emptyList()
            return emptyList()
        }
        val list = runCatching {
            val plain = decrypt(f.readBytes()) ?: return@runCatching emptyList()
            val arr = JSONArray(String(plain, Charsets.UTF_8))
            val out = ArrayList<SavedCredential>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").ifBlank { "pw_${i}_${o.optLong("c")}" }
                val host = canonicalHost(o.optString("h"))
                val pw = o.optString("p")
                if (host.isEmpty() || pw.isEmpty()) continue
                out.add(
                    SavedCredential(
                        id = id,
                        host = host,
                        url = o.optString("u").ifBlank { "https://$host" },
                        username = o.optString("n"),
                        password = pw,
                        createdAt = o.optLong("c", 0L),
                        updatedAt = o.optLong("m", 0L)
                    )
                )
            }
            out.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
        cached = list
        return list
    }

    @Synchronized
    private fun saveLocked(ctx: Context, list: List<SavedCredential>): Boolean {
        val arr = JSONArray()
        list.take(500).forEach { c ->
            arr.put(
                JSONObject()
                    .put("id", c.id)
                    .put("h", c.host)
                    .put("u", c.url)
                    .put("n", c.username)
                    .put("p", c.password)
                    .put("c", c.createdAt)
                    .put("m", c.updatedAt)
            )
        }
        val ok = runCatching {
            val enc = encrypt(arr.toString().toByteArray(Charsets.UTF_8))
            val dst = vaultFile(ctx)
            val tmp = File(dst.parentFile, "$VAULT_FILE.tmp")
            tmp.writeBytes(enc)
            if (!tmp.renameTo(dst)) {
                dst.writeBytes(enc)
                tmp.delete()
            }
            true
        }.getOrDefault(false)
        if (ok) {
            cached = list.take(500)
            bump()
        }
        return ok
    }

    private val MULTI_PART_TLDS = setOf(
        "co.in", "ac.in", "org.in", "gov.in", "edu.in", "net.in", "res.in", "nic.in",
        "co.uk", "ac.uk", "org.uk", "gov.uk", "com.au", "net.au", "org.au", "edu.au",
        "co.jp", "ne.jp", "or.jp", "com.br", "com.mx", "com.cn", "com.sg", "com.hk",
        "co.nz", "co.kr", "co.za", "com.tr", "com.tw", "com.my", "com.pk", "com.bd"
    )

    /** Extracts the registrable base domain (e.g. `accounts.google.com` -> `google.com`, `erp.manit.ac.in` -> `manit.ac.in`). */
    fun registrableDomain(host: String): String {
        val clean = canonicalHost(host)
        if (clean.isEmpty() || clean.all { it.isDigit() || it == '.' }) return clean
        val parts = clean.split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return clean
        val last2 = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (last2 in MULTI_PART_TLDS && parts.size >= 3) {
            "${parts[parts.size - 3]}.$last2"
        } else {
            last2
        }
    }

    /**
     * Matches credentials for [urlOrHost]:
     *  - Exact host matches first
     *  - Parent/subdomain & sibling subdomain matches under the same registrable domain second
     *    (e.g. `accounts.google.com` <-> `google.com` <-> `mail.google.com`).
     */
    fun forHost(ctx: Context, urlOrHost: String?): List<SavedCredential> {
        val target = canonicalHost(urlOrHost)
        if (target.isEmpty()) return emptyList()
        val targetReg = registrableDomain(target)
        val exact = ArrayList<SavedCredential>()
        val related = ArrayList<SavedCredential>()
        for (c in all(ctx)) {
            if (c.host == target) {
                exact.add(c)
            } else if (
                target.endsWith(".${c.host}") ||
                c.host.endsWith(".$target") ||
                (targetReg.contains('.') && registrableDomain(c.host) == targetReg)
            ) {
                related.add(c)
            }
        }
        return exact + related
    }

    /** Matches saved logins for native Android app package names (e.g. `com.github.android` -> `github`). */
    fun forAppPackage(ctx: Context, packageName: String?): List<SavedCredential> {
        val pkg = packageName.orEmpty().lowercase(Locale.US).trim()
        if (pkg.isEmpty()) return emptyList()
        val ignore = setOf("com", "org", "net", "io", "in", "co", "app", "android", "mobile", "client", "lite", "pro", "free", "mshop", "shopping")
        val tokens = pkg.split('.').filter { it.length >= 3 && it !in ignore }
        if (tokens.isEmpty()) return emptyList()
        return all(ctx).filter { c ->
            val label = registrableDomain(c.host).substringBefore('.')
            label.length >= 3 && tokens.any { tok -> tok == label || tok.contains(label) || label.contains(tok) }
        }
    }

    fun search(ctx: Context, query: String): List<SavedCredential> {
        val q = query.trim()
        val list = all(ctx)
        if (q.isEmpty()) return list
        return list.filter { it.host.contains(q, true) || it.username.contains(q, true) || it.url.contains(q, true) }
    }

    @Synchronized
    fun upsert(ctx: Context, hostOrUrl: String, url: String, username: String, password: String): Boolean {
        val host = canonicalHost(hostOrUrl.ifBlank { url })
        val cleanUser = username.trim()
        if (host.isEmpty() || password.isEmpty()) return false
        val now = System.currentTimeMillis()
        val cur = all(ctx).toMutableList()
        val idx = cur.indexOfFirst { it.host == host && it.username.equals(cleanUser, ignoreCase = true) }
        val cleanUrl = url.trim().takeIf { it.startsWith("http", true) } ?: "https://$host"
        if (idx >= 0) {
            val old = cur[idx]
            cur[idx] = old.copy(url = cleanUrl, username = cleanUser, password = password, updatedAt = now)
        } else {
            val id = "pw_" + now.toString(36) + "_" + (rng.nextInt() and 0xFFFF).toString(16)
            cur.add(0, SavedCredential(id, host, cleanUrl, cleanUser, password, now, now))
        }
        cur.sortByDescending { it.updatedAt }
        return saveLocked(ctx, cur)
    }

    @Synchronized
    fun updateById(ctx: Context, id: String, hostOrUrl: String, username: String, password: String): Boolean {
        val host = canonicalHost(hostOrUrl)
        if (host.isEmpty() || password.isEmpty()) return false
        val cur = all(ctx).toMutableList()
        val idx = cur.indexOfFirst { it.id == id }
        if (idx < 0) return false
        val old = cur[idx]
        val newUrl = if (host == old.host) old.url else "https://$host"
        cur[idx] = old.copy(host = host, url = newUrl, username = username.trim(), password = password, updatedAt = System.currentTimeMillis())
        cur.sortByDescending { it.updatedAt }
        return saveLocked(ctx, cur)
    }

    @Synchronized
    fun delete(ctx: Context, id: String): Boolean {
        val next = all(ctx).filterNot { it.id == id }
        return saveLocked(ctx, next)
    }

    @Synchronized
    fun clearAll(ctx: Context) {
        cached = emptyList()
        runCatching { vaultFile(ctx).delete() }
        bump()
    }

    // ── Password Generator (Cryptographically Secure) ────────────────────────

    private const val LOWER = "abcdefghijkmnopqrstuvwxyz"
    private const val UPPER = "ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val DIGITS = "23456789"
    private const val SYMBOLS = "!@#\$%^&*()-_=+[]{}?"

    fun generate(
        length: Int = 20,
        useUpper: Boolean = true,
        useLower: Boolean = true,
        useDigits: Boolean = true,
        useSymbols: Boolean = true
    ): String {
        val len = length.coerceIn(8, 36)
        val pools = ArrayList<String>(4)
        if (useLower) pools.add(LOWER)
        if (useUpper) pools.add(UPPER)
        if (useDigits) pools.add(DIGITS)
        if (useSymbols) pools.add(SYMBOLS)
        if (pools.isEmpty()) pools.add(LOWER + DIGITS)
        val allChars = pools.joinToString("")
        val chars = CharArray(len)
        var pos = 0
        for (p in pools) {
            if (pos < len) chars[pos++] = p[rng.nextInt(p.length)]
        }
        while (pos < len) {
            chars[pos++] = allChars[rng.nextInt(allChars.length)]
        }
        // Fisher-Yates unbiased shuffle
        for (i in len - 1 downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = chars[i]
            chars[i] = chars[j]
            chars[j] = tmp
        }
        return chars.concatToString()
    }

    // ── Strength Checker & Local Duplicate Detection ─────────────────────────

    private val COMMON_WEAK = setOf(
        "password", "123456", "12345678", "123456789", "qwerty", "abc123",
        "admin", "letmein", "welcome", "111111", "000000", "iloveyou", "pass1234"
    )

    fun evaluateStrength(pw: String): PasswordStrength {
        if (pw.isEmpty()) return PasswordStrength(0, "Empty", "Enter a password")
        val low = pw.lowercase(Locale.US)
        if (low in COMMON_WEAK || pw.length < 6) {
            return PasswordStrength(0, "Very weak", "Too short or commonly guessed")
        }
        var pool = 0
        val hasLower = pw.any { it.isLowerCase() }
        val hasUpper = pw.any { it.isUpperCase() }
        val hasDigit = pw.any { it.isDigit() }
        val hasSym = pw.any { !it.isLetterOrDigit() }
        if (hasLower) pool += 26
        if (hasUpper) pool += 26
        if (hasDigit) pool += 10
        if (hasSym) pool += 28
        val uniqueRatio = pw.toSet().size.toFloat() / pw.length.toFloat()
        val bits = pw.length * (kotlin.math.ln(pool.coerceAtLeast(10).toDouble()) / kotlin.math.ln(2.0)) *
            if (uniqueRatio < 0.45f) 0.65 else 1.0
        val missing = buildList {
            if (pw.length < 12) add("12+ chars")
            if (!hasUpper) add("uppercase")
            if (!hasDigit) add("number")
            if (!hasSym) add("symbol")
        }
        val hint = if (missing.isEmpty()) "High entropy" else "Add ${missing.take(2).joinToString(" & ")}"
        return when {
            bits < 36.0 -> PasswordStrength(1, "Weak", hint)
            bits < 55.0 -> PasswordStrength(2, "Fair", hint)
            bits < 78.0 -> PasswordStrength(3, "Strong", "Good protection")
            else -> PasswordStrength(4, "Very strong", "Excellent protection")
        }
    }

    /** Returns IDs of credentials whose passwords are reused in 2+ saved logins. */
    fun duplicateIds(list: List<SavedCredential>): Set<String> {
        val counts = HashMap<String, Int>()
        list.forEach { c -> counts[c.password] = (counts[c.password] ?: 0) + 1 }
        return list.filter { (counts[it.password] ?: 0) > 1 }.map { it.id }.toSet()
    }

    // ── Opt-In Breach Check (HIBP k-Anonymity — 5-char SHA-1 prefix ONLY) ───

    private const val HEX_UPPER = "0123456789ABCDEF"

    private fun sha1Upper(text: String): String {
        val d = MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8))
        val out = CharArray(d.size * 2)
        for (i in d.indices) {
            val b = d[i].toInt() and 0xFF
            out[i * 2] = HEX_UPPER[b ushr 4]
            out[i * 2 + 1] = HEX_UPPER[b and 0xF]
        }
        return out.concatToString()
    }

    /**
     * Checks passwords against Have I Been Pwned using k-anonymity (blocking: run off main thread!).
     * Only the 5-char SHA-1 prefix is sent; the full hash and password never leave the device.
     * Returns map of `credentialId -> breachCount` for compromised entries.
     */
    fun checkBreachesHibp(list: List<SavedCredential>): Map<String, Int> {
        val byPrefix = LinkedHashMap<String, MutableList<Pair<String, String>>>()
        for (c in list) {
            val sha = sha1Upper(c.password)
            val prefix = sha.substring(0, 5)
            val suffix = sha.substring(5)
            byPrefix.getOrPut(prefix) { ArrayList() }.add(c.id to suffix)
        }
        val compromised = HashMap<String, Int>()
        for ((prefix, entries) in byPrefix) {
            val body = runCatching {
                val conn = (URL("https://api.pwnedpasswords.com/range/$prefix").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5_000
                    readTimeout = 6_000
                    setRequestProperty("User-Agent", "AurexBrowser/4.2.0")
                    setRequestProperty("Add-Padding", "true")
                }
                try {
                    if (conn.responseCode != 200) return@runCatching null
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } finally {
                    runCatching { conn.disconnect() }
                }
            }.getOrNull() ?: continue
            val map = HashMap<String, Int>()
            body.lineSequence().forEach { line ->
                val idx = line.indexOf(':')
                if (idx > 0) {
                    val suf = line.substring(0, idx).trim().uppercase(Locale.US)
                    val cnt = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                    if (cnt > 0) map[suf] = cnt
                }
            }
            for ((id, suffix) in entries) {
                val hits = map[suffix] ?: 0
                if (hits > 0) compromised[id] = hits
            }
        }
        return compromised
    }

    // ── Standard CSV Import / Export (Chrome / Firefox / Edge / Bitwarden) ──

    private fun csvEscape(field: String): String {
        val needQuote = field.contains(',') || field.contains('"') || field.contains('\n') || field.contains('\r')
        return if (needQuote) "\"" + field.replace("\"", "\"\"") + "\"" else field
    }

    fun exportCsv(ctx: Context): String {
        val sb = StringBuilder("name,url,username,password\n")
        all(ctx).forEach { c ->
            sb.append(csvEscape(c.host)).append(',')
                .append(csvEscape(c.url)).append(',')
                .append(csvEscape(c.username)).append(',')
                .append(csvEscape(c.password)).append('\n')
        }
        return sb.toString()
    }

    private fun parseCsvRow(line: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"'); i += 2; continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    cur.append(ch)
                }
            } else {
                when (ch) {
                    ',' -> { out.add(cur.toString()); cur.setLength(0) }
                    '"' -> inQuotes = true
                    else -> cur.append(ch)
                }
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    @Synchronized
    fun importCsv(ctx: Context, raw: String): Int {
        val lines = raw.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').lines()
            .filter { it.isNotBlank() }
        if (lines.size < 2) return 0
        val header = parseCsvRow(lines[0]).map { it.trim().lowercase(Locale.US) }
        val urlIdx = header.indexOfFirst { it == "url" || it == "login_uri" || it == "origin" }
        val nameIdx = header.indexOfFirst { it == "name" || it == "title" || it == "site" }
        val userIdx = header.indexOfFirst { it == "username" || it == "login_username" || it == "user" || it == "email" }
        val passIdx = header.indexOfFirst { it == "password" || it == "login_password" }
        if (passIdx < 0 || (urlIdx < 0 && nameIdx < 0)) return 0

        var imported = 0
        for (i in 1 until lines.size) {
            val cols = parseCsvRow(lines[i])
            val pw = cols.getOrNull(passIdx)?.trim().orEmpty()
            if (pw.isEmpty()) continue
            val u = cols.getOrNull(urlIdx)?.trim().orEmpty()
            val n = cols.getOrNull(nameIdx)?.trim().orEmpty()
            val user = cols.getOrNull(userIdx)?.trim().orEmpty()
            val host = canonicalHost(u.ifBlank { n })
            if (host.isEmpty()) continue
            if (upsert(ctx, host, u.ifBlank { "https://$host" }, user, pw)) imported++
        }
        return imported
    }

    // ── WebView Form Detection & React/Vue/Angular-Compatible Autofill ──────

    /**
     * Document-start & onPageFinished script (idempotent, skipped on Instagram/Meta):
     *  - Detects focus on BOTH username/email fields (2-step logins!) AND password fields, including inside Shadow DOMs.
     *  - Remembers Step-1 username in `sessionStorage` so Step-2 password-only logins still capture the username.
     *  - Captures login submissions via `<form>` submit, button/link click, Enter key, and `pagehide`.
     */
    const val PASSWORD_JS = """(function(){
if(window.__axPassHooked)return;
window.__axPassHooked=1;
var lastSub='';
var STEP_KEY='__axStepUser_v1';
function getHost(){
 try{
  if(location.hostname)return location.hostname;
  if(document.referrer)return new URL(document.referrer).hostname||'';
 }catch(e){}
 return '';
}
function allInputs(root){
 var out=[];
 function walk(node){
  if(!node)return;
  try{
   if(node.tagName==='INPUT'){out.push(node);}
   if(node.shadowRoot)walk(node.shadowRoot);
   var ch=node.children;
   if(ch){for(var i=0;i<ch.length;i++)walk(ch[i]);}
  }catch(e){}
 }
 walk(root||document.documentElement||document);
 return out;
}
function isVisible(el){
 try{
  if(!el||el.disabled||el.readOnly||el.type==='hidden')return false;
  var r=el.getBoundingClientRect();
  if(r.width<20||r.height<12)return false;
  var cs=getComputedStyle(el);
  return cs.display!=='none'&&cs.visibility!=='hidden'&&parseFloat(cs.opacity)!==0;
 }catch(e){return false;}
}
function isPasswordInput(el){
 if(!el||el.tagName!=='INPUT')return false;
 var t=(el.type||'').toLowerCase();
 var ac=(el.autocomplete||'').toLowerCase();
 return t==='password'||ac==='current-password'||ac==='new-password';
}
function isNewPasswordInput(el){
 if(!el)return false;
 var ac=(el.autocomplete||'').toLowerCase();
 if(ac==='new-password')return true;
 var meta=((el.name||'')+' '+(el.id||'')+' '+(el.placeholder||'')+' '+(el.getAttribute('aria-label')||'')+' '+location.pathname).toLowerCase();
 return /confirm|repeat|new.?pass|create.?pass|register|signup|sign-up|reset.?pass/.test(meta);
}
function isUsernameInput(el){
 if(!el||el.tagName!=='INPUT')return false;
 var t=(el.type||'text').toLowerCase();
 if(t!=='email'&&t!=='text'&&t!=='tel'&&t!=='')return false;
 var ac=(el.autocomplete||'').toLowerCase();
 if(ac==='username'||ac==='email'||ac==='tel')return true;
 if(t==='email')return true;
 var meta=((el.name||'')+' '+(el.id||'')+' '+(el.placeholder||'')+' '+(el.getAttribute('aria-label')||'')).toLowerCase();
 if(/search|query|otp|code|captcha|coupon|promo|zip|postal|city|address|comment|message|title/.test(meta))return false;
 if(/user|email|e-mail|login|log.?in|sign.?in|account|identifier|phone|mobile|member|handle|roll|scholar|enroll|uid|uname/.test(meta))return true;
 // Also match a visible text input sitting inside the same form as a password field
 try{
  var f=el.form;
  if(f&&f.querySelector('input[type="password"]'))return true;
 }catch(e){}
 return false;
}
function saveStepUser(val){
 try{
  var v=(val||'').trim();
  if(v.length>=2&&v.length<=120)sessionStorage.setItem(STEP_KEY,v);
 }catch(e){}
}
function readStepUser(){
 try{return (sessionStorage.getItem(STEP_KEY)||'').trim();}catch(e){return '';}
}
function findUserFor(pw){
 try{
  var ins=allInputs((pw&&pw.form)||document.documentElement||document);
  var best='';
  for(var i=0;i<ins.length;i++){
   var el=ins[i];
   if(el===pw)break;
   if(el.disabled||el.type==='hidden'||isPasswordInput(el)||el.type==='checkbox'||el.type==='radio'||el.type==='submit'||el.type==='button')continue;
   var v=(el.value||'').trim();
   if(!v)continue;
   if(isUsernameInput(el))return v;
   var t=(el.type||'text').toLowerCase();
   if(t==='text'||t==='tel'||t==='email')best=v;
  }
  return best||readStepUser();
 }catch(e){return readStepUser();}
}
function reportFrom(root){
 try{
  var api=window.AurexPass;if(!api||!api.onCredentialSubmit)return;
  var ins=allInputs(root||document.documentElement||document);
  var pwEl=null;
  for(var i=0;i<ins.length;i++){
   if(isPasswordInput(ins[i])&&ins[i].value&&ins[i].value.length>=3){pwEl=ins[i];break;}
  }
  if(!pwEl){
   // Even without a password field yet (Step 1), save typed username for Step 2!
   for(var j=0;j<ins.length;j++){
    if(isUsernameInput(ins[j])&&ins[j].value&&ins[j].value.trim().length>=2){saveStepUser(ins[j].value);break;}
   }
   return;
  }
  var u=findUserFor(pwEl);
  if(u)saveStepUser(u);
  var p=pwEl.value;
  var h=getHost();
  var sig=h+'|'+u+'|'+p.length;
  if(sig===lastSub)return;
  lastSub=sig;
  setTimeout(function(){lastSub='';},4500);
  api.onCredentialSubmit(h,location.href||'',u,p);
 }catch(e){}
}
function notifyFocus(el){
 try{
  if(!el||el.tagName!=='INPUT'||!isVisible(el))return;
  var api=window.AurexPass;if(!api)return;
  var h=getHost();if(!h)return;
  if(isPasswordInput(el)){
   window.__axActivePw=el;
   window.__axActiveInput=el;
   var isNew=isNewPasswordInput(el);
   if(api.onLoginFieldFocus)api.onLoginFieldFocus(h,isNew?2:1);
   else if(api.onPasswordFocus)api.onPasswordFocus(h,!!isNew);
  }else if(isUsernameInput(el)){
   window.__axActiveUser=el;
   window.__axActiveInput=el;
   if(api.onLoginFieldFocus)api.onLoginFieldFocus(h,0);
  }
 }catch(e){}
}
document.addEventListener('focusin',function(ev){
 var t=ev&&(ev.composedPath?ev.composedPath()[0]:ev.target);
 notifyFocus(t);
},true);
document.addEventListener('click',function(ev){
 try{
  var t=ev&&(ev.composedPath?ev.composedPath()[0]:ev.target);
  if(t&&t.tagName==='INPUT'){notifyFocus(t);return;}
  var btn=t&&t.closest?t.closest('button,input[type="submit"],[role="button"],a'):null;
  if(btn)reportFrom(btn.form||document);
 }catch(e){}
},true);
document.addEventListener('input',function(ev){
 try{
  var t=ev&&(ev.composedPath?ev.composedPath()[0]:ev.target);
  if(t&&isUsernameInput(t)&&t.value)saveStepUser(t.value);
 }catch(e){}
},true);
document.addEventListener('keydown',function(ev){
 try{
  if(ev&&(ev.key==='Enter'||ev.keyCode===13)){
   var t=ev.composedPath?ev.composedPath()[0]:ev.target;
   reportFrom((t&&t.form)||document);
  }
 }catch(e){}
},true);
document.addEventListener('submit',function(ev){reportFrom(ev&&ev.target);},true);
window.addEventListener('pagehide',function(){reportFrom(document);},true);
})();"""

    /**
     * Bulletproof autofill script supporting:
     *  - Standard single-screen logins (fills both username + password)
     *  - 2-step logins (Step 1 username-only screen OR Step 2 password-only screen)
     *  - Open Shadow DOMs, same-origin iframes, React `_valueTracker`, Vue, Angular & Lit inputs
     * Returns `"both"`, `"user"`, `"pass"`, or `"none"`.
     */
    fun fillScript(username: String, password: String): String {
        val qu = JSONObject.quote(username)
        val qp = JSONObject.quote(password)
        return """(function(){try{
var U=$qu,P=$qp;
function collectInputs(doc){
 var out=[];
 function walk(node){
  if(!node)return;
  try{
   if(node.tagName==='INPUT')out.push(node);
   if(node.shadowRoot)walk(node.shadowRoot);
   if(node.tagName==='IFRAME'){
    try{if(node.contentDocument)walk(node.contentDocument.documentElement);}catch(e){}
   }
   var ch=node.children;
   if(ch){for(var i=0;i<ch.length;i++)walk(ch[i]);}
  }catch(e){}
 }
 walk(doc.documentElement||doc);
 return out;
}
function isVis(el){
 try{
  if(!el||!el.isConnected||el.disabled||el.readOnly||el.type==='hidden')return false;
  var r=el.getBoundingClientRect();
  if(r.width<20||r.height<12)return false;
  var cs=getComputedStyle(el);
  return cs.display!=='none'&&cs.visibility!=='hidden'&&parseFloat(cs.opacity)!==0;
 }catch(e){return false;}
}
function setVal(el,val){
 if(!el||!val)return false;
 try{el.focus();}catch(e){}
 var tracker=el._valueTracker;
 var prev=el.value;
 var proto=(el.ownerDocument&&el.ownerDocument.defaultView&&el.ownerDocument.defaultView.HTMLInputElement)?el.ownerDocument.defaultView.HTMLInputElement.prototype:window.HTMLInputElement.prototype;
 var desc=Object.getOwnPropertyDescriptor(proto,'value');
 if(desc&&desc.set)desc.set.call(el,val);else el.value=val;
 if(tracker&&tracker.setValue){try{tracker.setValue(prev===val?'':prev);}catch(e){}}
 try{el.dispatchEvent(new KeyboardEvent('keydown',{bubbles:true,key:'a'}));}catch(e){}
 try{el.dispatchEvent(new InputEvent('input',{bubbles:true,composed:true,inputType:'insertText',data:val}));}
 catch(e){try{el.dispatchEvent(new Event('input',{bubbles:true,composed:true}));}catch(e2){}}
 try{el.dispatchEvent(new KeyboardEvent('keyup',{bubbles:true,key:'a'}));}catch(e){}
 try{el.dispatchEvent(new Event('change',{bubbles:true,composed:true}));}catch(e){}
 return true;
}
var ins=collectInputs(document);
var pw=isVis(window.__axActivePw)?window.__axActivePw:null;
if(!pw){
 for(var i=0;i<ins.length;i++){
  var e=ins[i],t=(e.type||'').toLowerCase(),ac=(e.autocomplete||'').toLowerCase();
  if((t==='password'||ac==='current-password'||ac==='new-password')&&isVis(e)){pw=e;break;}
 }
}
var userEl=isVis(window.__axActiveUser)?window.__axActiveUser:null;
if(!userEl){
 var searchList=pw&&pw.form?collectInputs(pw.form):ins;
 for(var j=0;j<searchList.length;j++){
  var el=searchList[j];
  if(el===pw)break;
  if(!isVis(el))continue;
  var tt=(el.type||'text').toLowerCase();
  if(tt!=='email'&&tt!=='text'&&tt!=='tel'&&tt!=='')continue;
  var ac2=(el.autocomplete||'').toLowerCase();
  var meta=((el.name||'')+' '+(el.id||'')+' '+(el.placeholder||'')+' '+(el.getAttribute('aria-label')||'')).toLowerCase();
  if(tt==='email'||ac2==='username'||ac2==='email'||/user|email|login|phone|mobile|account|identifier|roll|scholar|uid/.test(meta)){
   userEl=el;break;
  }
  if(!userEl&&pw)userEl=el;
 }
}
if(!userEl&&!pw&&isVis(window.__axActiveInput)){
 var a=window.__axActiveInput;
 if((a.type||'').toLowerCase()==='password')pw=a;else userEl=a;
}
var didU=false,didP=false;
if(userEl&&U){didU=setVal(userEl,U);try{sessionStorage.setItem('__axStepUser_v1',U);}catch(e){}}
if(pw&&P){didP=setVal(pw,P);}
if(didU&&didP)return 'both';
if(didP)return 'pass';
if(didU)return 'user';
return 'none';
}catch(e){return 'none';}})();"""
    }

    /** Fills a freshly generated strong password into the focused password field (and confirm field if present). */
    fun fillGeneratedScript(password: String): String {
        val qp = JSONObject.quote(password)
        return """(function(){try{
var P=$qp;
function collectPw(doc){
 var out=[];
 function walk(node){
  if(!node)return;
  try{
   if(node.tagName==='INPUT'&&(node.type||'').toLowerCase()==='password')out.push(node);
   if(node.shadowRoot)walk(node.shadowRoot);
   var ch=node.children;
   if(ch){for(var i=0;i<ch.length;i++)walk(ch[i]);}
  }catch(e){}
 }
 walk(doc.documentElement||doc);
 return out;
}
function setVal(el,val){
 if(!el)return;
 try{el.focus();}catch(e){}
 var tracker=el._valueTracker;
 var prev=el.value;
 var desc=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');
 if(desc&&desc.set)desc.set.call(el,val);else el.value=val;
 if(tracker&&tracker.setValue){try{tracker.setValue(prev===val?'':prev);}catch(e){}}
 try{el.dispatchEvent(new InputEvent('input',{bubbles:true,composed:true,inputType:'insertText',data:val}));}
 catch(e){try{el.dispatchEvent(new Event('input',{bubbles:true,composed:true}));}catch(e2){}}
 try{el.dispatchEvent(new Event('change',{bubbles:true,composed:true}));}catch(e){}
}
var pws=collectPw(document);
var pw=(window.__axActivePw&&window.__axActivePw.isConnected)?window.__axActivePw:null;
if(!pw){
 for(var i=0;i<pws.length;i++){var r=pws[i].getBoundingClientRect();if(r.width>16&&r.height>10){pw=pws[i];break;}}
}
if(!pw)return false;
setVal(pw,P);
for(var k=0;k<pws.length;k++){
 if(pws[k]!==pw&&!pws[k].value){
  var rk=pws[k].getBoundingClientRect();
  if(rk.width>16&&rk.height>10)setVal(pws[k],P);
 }
}
return true;
}catch(e){return false;}})();"""
    }
}
