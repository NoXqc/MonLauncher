package mon.launcher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import mon.launcher.core.AdbSetup
import mon.launcher.core.AdbStep

/**
 * Settings > Home button: whether the Home button service is on, and the ADB commands that turn it on
 * and set MonLauncher as the default home app, sent to a phone or computer to copy from.
 */
@Composable
fun HomeButtonPanel(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var serviceOn by remember { mutableStateOf(HomeButtonService.isEnabled(context)) }
    var defaultHome by remember { mutableStateOf(DiagnosticsReport.isDefaultHome(context)) }
    var sharing by remember { mutableStateOf(false) }
    // The commands are usually run while this panel is open, so it follows along.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            serviceOn = HomeButtonService.isEnabled(context)
            defaultHome = DiagnosticsReport.isDefaultHome(context)
        }
    }
    GlassPanel("Home button", width = 600.dp, onDismiss = onDismiss) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { awaitFocus { first } }
        PanelNote(
            "Google TV's own home screen keeps the Home button even when MonLauncher is the default. " +
                "The Home button service fixes that: it only listens for Home and opens MonLauncher.",
            Modifier.padding(bottom = 4.dp),
        )
        InfoRow("Home button service", if (serviceOn) "On" else "Off")
        InfoRow("Default home app", if (defaultHome) "MonLauncher" else "Another app")
        PanelRow(first, onSelect = { sharing = true }) {
            BasicText("ADB commands on your phone", style = PanelText.row)
            BasicText("›", style = PanelText.value)
        }
        PanelRow(remember { FocusRequester() }, onSelect = { openAccessibilitySettings(context) }) {
            BasicText("Accessibility settings", style = PanelText.row)
            BasicText("›", style = PanelText.value)
        }
        PanelNote(
            "Some TVs let you turn on \"MonLauncher Home button\" in Accessibility settings. " +
                "If it's greyed out, use the ADB commands.",
            Modifier.padding(top = 4.dp),
        )
    }
    if (sharing) AdbCommandsSharePanel(onDismiss = { sharing = false })
}

private fun openAccessibilitySettings(context: Context) {
    runCatching {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        logProblem("Couldn't open accessibility settings", it)
        openAndroidSettings(context)
    }
}

/** Serves the commands, filled in for this TV, on the local network while shown. */
@Composable
private fun AdbCommandsSharePanel(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var address by remember { mutableStateOf<String?>(null) }
    val server = remember {
        LanServer { request ->
            when {
                request.method == "GET" && request.path == "/" ->
                    LanServer.Response(200, "text/html; charset=utf-8", adbPage(context, address).toByteArray())
                else -> LanServer.Response.text(404, "Not found")
            }
        }
    }
    var started by remember { mutableStateOf(true) }
    DisposableEffect(server) {
        started = server.start()
        address = server.address(context)
        onDispose { server.stop() }
    }
    LaunchedEffect(Unit) {
        delay(LAN_PAGE_MINUTES * 60_000L)
        onDismiss()
    }
    LanAddressPanel(
        title = "ADB commands",
        address = address,
        failed = !started,
        instructions = "Scan with a phone camera, or on a computer on the same Wi-Fi open:",
        footer = "The page lists the commands for this TV, each with a copy button. Back closes this page.",
        onDismiss = onDismiss,
    )
}

/** Read again on every visit, so a reload shows what the commands already changed. */
private fun adbPage(context: Context, pageAddress: String?): String {
    val service = HomeButtonService.flattened(context)
    val current = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    val stock = HomeButtonService.otherHomes(context)
    val steps = AdbSetup.steps(
        packageName = context.packageName,
        service = service,
        homeActivity = android.content.ComponentName(context, MainActivity::class.java).flattenToShortString(),
        currentServices = current,
        stockHomes = stock,
        sdk = Build.VERSION.SDK_INT,
    )
    val undo = AdbSetup.undo(service, current, stock)
    val host = pageAddress?.substringAfter("://")?.substringBefore(':')
    val connect = AdbStep(
        "Connect to the TV",
        "Turn on Network debugging (or Wireless debugging) in the TV's Developer options first. " +
            "Android 14 TVs show a pairing code under Wireless debugging: run adb pair with the address and code shown there, then connect with the port shown there.",
        listOf("adb connect ${host ?: "<the TV's address>"}:5555"),
    )
    return commandsPage(
        status = listOf(
            "Home button service" to if (HomeButtonService.isEnabled(context)) "On" else "Off",
            "Default home app" to if (DiagnosticsReport.isDefaultHome(context)) "MonLauncher" else "Another app",
            "TV" to "${deviceName()}, Android ${Build.VERSION.RELEASE}",
        ),
        steps = listOf(connect) + steps,
        undo = undo,
    )
}

private fun esc(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

private fun commandsPage(status: List<Pair<String, String>>, steps: List<AdbStep>, undo: AdbStep): String {
    fun stepHtml(step: AdbStep, number: String) = """
  <section>
    <h2>${if (number.isEmpty()) "" else "<span class=\"n\">$number</span>"}${esc(step.title)}</h2>
    <p>${esc(step.note)}</p>
    ${step.commands.joinToString("\n    ") { "<div class=\"cmd\"><code>${esc(it)}</code><button type=\"button\">Copy</button></div>" }}
  </section>"""
    val all = (steps.flatMap { it.commands }).joinToString("\n")
    return """
<!doctype html>
<html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>ADB commands · MonLauncher</title>
<style>
  :root { color-scheme: dark; }
  body { margin: 0 auto; max-width: 760px; padding: 20px 16px 40px; background: #16161a; color: #fff; font: 16px/1.45 system-ui, sans-serif; }
  h1 { margin: 0 0 4px; font-size: 24px; }
  h2 { margin: 0 0 4px; font-size: 18px; display: flex; align-items: center; gap: 10px; }
  p { margin: 0 0 10px; color: rgba(255,255,255,.65); }
  .n { display: inline-grid; place-items: center; width: 26px; height: 26px; border-radius: 50%; background: rgba(255,255,255,.14); font-size: 14px; }
  section { margin-top: 18px; padding: 14px; border-radius: 14px; background: rgba(255,255,255,.06); }
  .status { display: grid; grid-template-columns: auto 1fr; gap: 2px 14px; margin: 12px 0 0; color: rgba(255,255,255,.8); }
  .status dd { margin: 0; color: #fff; font-weight: 600; }
  .cmd { display: flex; gap: 8px; align-items: stretch; margin-top: 8px; }
  code { flex: 1; padding: 10px 12px; border-radius: 10px; background: #000; font: 13px/1.4 ui-monospace, Consolas, monospace; word-break: break-all; }
  button { flex: none; padding: 0 14px; border: 0; border-radius: 10px; background: #fff; color: #16161a; font: 600 14px system-ui, sans-serif; cursor: pointer; }
  button.done { background: #7ee2a8; }
  .all { margin-top: 14px; padding: 12px 18px; }
  .tip { margin-top: 18px; font-size: 14px; }
</style></head>
<body>
  <h1>MonLauncher · ADB commands</h1>
  <p>Run these on a computer with <a href="https://developer.android.com/tools/releases/platform-tools" style="color:#fff">ADB (platform-tools)</a>, in order. They're filled in for this TV. Reload the page to see what changed.</p>
  <dl class="status">${status.joinToString("") { "<dt>${esc(it.first)}</dt><dd>${esc(it.second)}</dd>" }}</dl>
  ${steps.mapIndexed { i, step -> stepHtml(step, "${i + 1}") }.joinToString("")}
  <button class="all" type="button" data-all="${esc(all)}">Copy all commands</button>
  ${stepHtml(undo, "")}
  <p class="tip">Using Git Bash on Windows? Put <code>MSYS_NO_PATHCONV=1</code> in front of each command, or Git Bash changes the slashes in them.</p>
<script>
  // Plain http on the local network isn't a secure context, so navigator.clipboard often isn't there.
  function copy(text, button) {
    function done() { button.classList.add("done"); var t = button.textContent; button.textContent = "Copied"; setTimeout(function () { button.classList.remove("done"); button.textContent = t; }, 1400); }
    if (navigator.clipboard && window.isSecureContext) { navigator.clipboard.writeText(text).then(done); return; }
    var area = document.createElement("textarea");
    area.value = text; area.style.position = "fixed"; area.style.opacity = "0";
    document.body.appendChild(area); area.select();
    try { document.execCommand("copy"); done(); } catch (e) {}
    area.remove();
  }
  document.querySelectorAll("button").forEach(function (b) {
    b.onclick = function () {
      copy(b.dataset.all || b.previousElementSibling.textContent, b);
    };
  });
</script>
</body></html>
"""
}
