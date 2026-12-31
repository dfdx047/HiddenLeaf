// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (c) 2026 DFD (dfdx047)
// Additional terms under GPLv3 Section 7(b) apply to DFD (dfdx047) contributions; see NOTICE.

package com.dfdx047.hiddenleaf

import android.app.Application
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dfdx047.hiddenleaf.data.ActivityLog
import com.dfdx047.hiddenleaf.data.AppUpdates
import com.dfdx047.hiddenleaf.data.CatalogState
import com.dfdx047.hiddenleaf.data.EngineSettings
import com.dfdx047.hiddenleaf.data.Renderer
import com.dfdx047.hiddenleaf.data.Net
import com.dfdx047.hiddenleaf.data.TextureCatalog
import com.dfdx047.hiddenleaf.data.UpdateState
import com.dfdx047.hiddenleaf.data.formatBytes
import com.dfdx047.hiddenleaf.data.FileMod
import com.dfdx047.hiddenleaf.data.GameDataInstaller
import com.dfdx047.hiddenleaf.data.IsoImage
import com.dfdx047.hiddenleaf.data.GamePaths
import com.dfdx047.hiddenleaf.data.GpuDriver
import com.dfdx047.hiddenleaf.data.GpuDrivers
import com.dfdx047.hiddenleaf.data.GpuProfiles
import com.dfdx047.hiddenleaf.data.DriverAsset
import com.dfdx047.hiddenleaf.data.DriverRelease
import com.dfdx047.hiddenleaf.data.DriverSource
import com.dfdx047.hiddenleaf.data.DriverSources
import com.dfdx047.hiddenleaf.data.PerfReport
import com.dfdx047.hiddenleaf.data.LastRun
import com.dfdx047.hiddenleaf.data.LogExport
import com.dfdx047.hiddenleaf.data.InstallState
import com.dfdx047.hiddenleaf.data.Mods
import com.dfdx047.hiddenleaf.data.TexturePack
import com.dfdx047.hiddenleaf.data.TexturePacks
import com.dfdx047.hiddenleaf.data.UiPrefs
import com.dfdx047.hiddenleaf.engine.EngineBridge
import com.dfdx047.hiddenleaf.touch.TouchConfig
import com.dfdx047.hiddenleaf.touch.TouchStore
import com.dfdx047.hiddenleaf.ui.theme.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/** A long operation in progress (shown as a bar with its text). */
data class Busy(val title: String, val detail: String = "")

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val paths = GamePaths(app).also {
        it.ensure()
        ActivityLog.init(it)
        ActivityLog.info("app", "opened: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}")
    }
    private val resolver = app.contentResolver
    private val installer = GameDataInstaller(app, paths, resolver)
    private val packs = TexturePacks(app, paths, resolver)
    private val mods = Mods(app, paths, resolver)
    private val settings = EngineSettings(paths.settings)
    private val ui = UiPrefs(app)

    val uiState = ui.state
    val engineAvailable = EngineBridge.isAvailable(app)

    private val _install = MutableStateFlow(installer.currentState())
    val install: StateFlow<InstallState> = _install.asStateFlow()

    private val _packs = MutableStateFlow<List<TexturePack>>(emptyList())
    val texturePacks: StateFlow<List<TexturePack>> = _packs.asStateFlow()

    private val _mods = MutableStateFlow<List<FileMod>>(emptyList())
    val fileMods: StateFlow<List<FileMod>> = _mods.asStateFlow()

    private val _settings = MutableStateFlow(settings.snapshot())
    val engineSettings: StateFlow<Map<String, Int>> = _settings.asStateFlow()

    private val touchStore = TouchStore(paths.root)
    private val _touch = MutableStateFlow(touchStore.load())
    /** The on-screen controller (touch_controls.json, read by the game's process at start). */
    val touch: StateFlow<TouchConfig> = _touch.asStateFlow()

    fun updateTouch(c: TouchConfig) {
        _touch.value = c
        viewModelScope.launch(Dispatchers.IO) { touchStore.save(c) }
    }

    // ---- GPU drivers (adrenotools) and bug reports

    private val drivers = GpuDrivers(app, resolver)
    private val _drivers = MutableStateFlow(drivers.list())
    val gpuDrivers: StateFlow<List<GpuDriver>> = _drivers.asStateFlow()
    private val _driver = MutableStateFlow(drivers.selected()?.id)
    /** The chosen driver's id; null = the system's. */
    val gpuDriver: StateFlow<String?> = _driver.asStateFlow()

    fun importDriver(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("driver", "import: ${ActivityLog.describe(resolver, uri)}")
        val r = runCatching { drivers.import(uri) }
        val d = r.getOrNull()
        _drivers.value = drivers.list()
        if (d == null) {
            ActivityLog.fail("driver", "import failed (not a driver .zip?)", r.exceptionOrNull())
            failed(R.string.fail_driver_title, str(R.string.driver_bad_zip))
        } else {
            ActivityLog.info("driver", "imported: ${d.name} (${d.id})")
            drivers.select(d.id)
            _driver.value = d.id
            say(str(R.string.driver_imported, d.name))
        }
    }

    fun selectDriver(id: String?) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("driver", "chosen: ${id ?: "the system's"}")
        drivers.select(id)
        _driver.value = drivers.selected()?.id
    }

    fun deleteDriver(d: GpuDriver) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("driver", "removed: ${d.name}")
        drivers.delete(d)
        _drivers.value = drivers.list()
        _driver.value = drivers.selected()?.id
    }

    private val _logShare = MutableSharedFlow<Uri>(extraBufferCapacity = 1)
    /** A report saved in Downloads, to offer for sharing. */
    val logShare: SharedFlow<Uri> = _logShare.asSharedFlow()

    fun exportLog() = viewModelScope.launch(Dispatchers.IO) {
        runCatching { LogExport(getApplication(), paths).saveToDownloads() }
            .onSuccess { (uri, name) ->
                say(str(R.string.log_saved, name))
                _logShare.tryEmit(uri)
            }
            .onFailure {
                ActivityLog.fail("log", "export failed", it)
                say(str(R.string.log_failed, it.message ?: ""))
            }
    }

    /** Saves a report and opens the share sheet at once (pages without the Debug page's log card, Textures). */
    fun exportLogAndShare() = viewModelScope.launch(Dispatchers.IO) {
        val log = autoLog()
        if (log == null) say(str(R.string.log_auto_failed)) else _texFail.value = TexFail("", log)
    }

    private val _busy = MutableStateFlow<Busy?>(null)
    val busy: StateFlow<Busy?> = _busy.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var installJob: Job? = null

    init {
        refreshAll()
        com.dfdx047.hiddenleaf.data.OnlineQuota.attach(app) // (Home shows the online service's free-plan notice)
    }

    // ---- renderer: Vulkan, or OpenGL ES (chosen by itself for Mali GPUs)

    private val _gpuName = MutableStateFlow("")
    /** The GPU's name as its OpenGL ES driver gives it ("" until known). */
    val gpuName: StateFlow<String> = _gpuName.asStateFlow()

    // ---- the GPU's tier and its settings (offered once; again from the Debug page)

    private val _gpuOffer = MutableStateFlow<GpuProfiles.Profile?>(null)
    /** Recommended settings for this GPU waiting for the player's yes or no (a dialog). */
    val gpuOffer: StateFlow<GpuProfiles.Profile?> = _gpuOffer.asStateFlow()

    fun gpuProfile(): GpuProfiles.Profile? = GpuProfiles.profile(_gpuName.value)

    fun offerGpuProfile() {
        val p = gpuProfile()
        if (p == null) say(str(R.string.gpu_unknown_tier, _gpuName.value.ifEmpty { "?" })) else _gpuOffer.value = p
    }

    fun acceptGpuOffer() = viewModelScope.launch(Dispatchers.IO) {
        val p = _gpuOffer.value ?: return@launch
        _gpuOffer.value = null
        GpuProfiles.apply(p, settings)
        _settings.value = settings.snapshot()
        say(str(R.string.gpu_applied))
    }

    fun declineGpuOffer() = viewModelScope.launch(Dispatchers.IO) {
        val p = _gpuOffer.value ?: return@launch
        _gpuOffer.value = null
        if (settings.get(EngineSettings.GPU_TIER, -1) == -1) settings.set(EngineSettings.GPU_TIER, -2 - p.tier) // (asked: not again)
        _settings.value = settings.snapshot()
    }

    // ---- the last run's numbers (Debug page)

    private val _perf = MutableStateFlow<PerfReport?>(null)
    val perf: StateFlow<PerfReport?> = _perf.asStateFlow()

    /** A report the app saved in Downloads by itself (a problem it saw), to name and to share. */
    data class SavedLog(val uri: Uri, val name: String)

    private fun autoLog(): SavedLog? = runCatching { LogExport(getApplication(), paths).saveToDownloads() }
        .getOrNull()?.let { (uri, name) -> SavedLog(uri, name) }

    private val _lastRun = MutableStateFlow<LastRun.Report?>(null)
    /** Why the game's last run stopped, when its log says it did not end well (shown once, as a dialog). */
    val lastRun: StateFlow<LastRun.Report?> = _lastRun.asStateFlow()
    private val _lastRunLog = MutableStateFlow<SavedLog?>(null)
    /** The report saved for it in Downloads (made at once: players rarely export one themselves). */
    val lastRunLog: StateFlow<SavedLog?> = _lastRunLog.asStateFlow()

    fun checkLastRun() = viewModelScope.launch(Dispatchers.IO) {
        // the GS could not open a device with the chosen driver (the engine leaves gs_failed.txt): back to the system's
        val gsFailed = java.io.File(paths.root, "gs_failed.txt")
        if (gsFailed.exists()) {
            val name = drivers.selected()?.name
            runCatching { gsFailed.delete() }
            if (name != null) {
                ActivityLog.fail("driver", "the GS could not start with $name: back to the system's driver")
                drivers.select(null)
                _driver.value = null
                failed(R.string.fail_driver_run_title, str(R.string.driver_gs_failed, name))
                return@launch
            }
        }
        runCatching { LastRun.check(paths) }.getOrNull()?.let {
            ActivityLog.fail("game", "the last run ended badly: ${it.problem}: ${it.detail}")
            _lastRunLog.value = autoLog()
            _lastRun.value = it
        }
    }

    fun dismissLastRun() {
        _lastRun.value = null
    }

    /** A texture pack that could not be installed: why, and the report saved for it in Downloads. */
    data class TexFail(val reason: String, val log: SavedLog?, val title: Int = R.string.texfail_title)

    private val _texFail = MutableStateFlow<TexFail?>(null)
    val texFail: StateFlow<TexFail?> = _texFail.asStateFlow()

    fun dismissTexFail() {
        _texFail.value = null
    }

    private fun texFailed(e: Exception) {
        ActivityLog.fail("textures", "install failed", e)
        _texFail.value = TexFail(e.message ?: e.javaClass.simpleName, autoLog())
    }

    /** Anything else that failed (the ISO, a driver, a mod, an update): logged, the report saved in Downloads at once,
     *  and the dialog with "Send log". */
    private fun failed(title: Int, reason: String) {
        _texFail.value = TexFail(reason, autoLog(), title)
    }

    fun refreshPerf() = viewModelScope.launch(Dispatchers.IO) { _perf.value = runCatching { PerfReport.read(paths) }.getOrNull() }

    // ---- drivers from their authors' GitHub releases (Drivers page)

    sealed interface DriverList {
        data object Loading : DriverList
        data object Failed : DriverList
        data class Loaded(val releases: List<DriverRelease>) : DriverList
    }

    private val _driverLists = MutableStateFlow<Map<DriverSource, DriverList>>(emptyMap())
    val driverLists: StateFlow<Map<DriverSource, DriverList>> = _driverLists.asStateFlow()

    fun loadDrivers(source: DriverSource, again: Boolean = false) {
        val now = _driverLists.value[source]
        if (!again && (now is DriverList.Loaded || now is DriverList.Loading)) return
        _driverLists.value = _driverLists.value + (source to DriverList.Loading)
        viewModelScope.launch {
            val r = runCatching { DriverSources.releases(source) }
            _driverLists.value = _driverLists.value + (source to (r.getOrNull()?.let { DriverList.Loaded(it) } ?: DriverList.Failed))
        }
    }

    fun downloadDriver(asset: DriverAsset) = work(str(R.string.busy_driver_download), R.string.fail_driver_title) {
        ActivityLog.info("driver", "download: ${asset.url}")
        paths.temp.mkdirs()
        val file = java.io.File(paths.temp, "driver-${System.currentTimeMillis()}.zip")
        try {
            Net.download(asset.url, file) { done, total ->
                setDetail(str(R.string.progress_downloading, formatBytes(done)) + if (total > 0) " / ${formatBytes(total)}" else "")
            }
            if (!Net.looksLikeZip(file)) throw IOException(str(R.string.err_download_not_zip))
            val d = drivers.importFile(file) ?: throw IOException(str(R.string.driver_bad_zip))
            drivers.select(d.id)
            _drivers.value = drivers.list()
            _driver.value = d.id
            ActivityLog.info("driver", "downloaded and imported: ${d.name}")
            say(str(R.string.driver_imported, d.name))
        } finally {
            file.delete()
        }
    }

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _gpuName.value = runCatching { Renderer.gpuName(paths) }.getOrDefault("")
            runCatching { Renderer.apply(settings, paths) }
            // Weak GPUs (tier 0-1: Adreno 3xx-620 incl. SD665/Adreno 610, Mali-G31/G51/G52/G57/G68/G71/G72, PowerVR, Xclipse 5xx):
            // automatically persist light_mode=1 (and 1x scale on tier 0) if not explicitly configured yet, including for Online play.
            val p = GpuProfiles.profile(_gpuName.value)
            if (p != null && p.tier <= 1) {
                val snap = settings.snapshot()
                if (EngineSettings.LIGHT_MODE !in snap) settings.set(EngineSettings.LIGHT_MODE, 1)
                if (p.tier == 0 && EngineSettings.SCALE4 !in snap) {
                    settings.set(EngineSettings.SCALE4, p.scale4)
                    settings.set(EngineSettings.SCALE, EngineSettings.wholeScale(p.scale4))
                }
            }
            _settings.value = settings.snapshot()
            // the GPU's recommended settings, offered once (GpuProfiles)
            if (p != null && settings.get(EngineSettings.GPU_TIER, -1) == -1) _gpuOffer.value = p
            _perf.value = runCatching { PerfReport.read(paths) }.getOrNull()
        }
    }

    fun setRenderer(choice: Int) = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("settings", "renderer: $choice (0 automatic, 1 Vulkan, 2 OpenGL ES), GPU ${_gpuName.value}")
        settings.set(EngineSettings.RENDERER, choice)
        runCatching { Renderer.apply(settings, paths) }
        _settings.value = settings.snapshot()
    }

    fun refreshAll() {
        viewModelScope.launch(Dispatchers.IO) {
            _packs.value = packs.list()
            _mods.value = mods.listMods()
            settings.load()
            _settings.value = settings.snapshot()
            _touch.value = touchStore.load() // (the game's own quick menu may have changed it)
        }
    }

    // ---- game data

    fun installFromIso(uri: Uri) {
        if (installJob?.isActive == true) return
        installJob = viewModelScope.launch {
            val started = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                ActivityLog.info("iso", "install from ${ActivityLog.describe(resolver, uri)}")
                ActivityLog.info("iso", "free space: ${paths.root.usableSpace / (1024 * 1024)} MB in ${paths.root}")
            }
            var step = ""
            try {
                val done = installer.install(uri) {
                    _install.value = it
                    if (it.step != step) {
                        step = it.step
                        ActivityLog.info("iso", "step: ${it.step} (${it.detail})")
                    }
                }
                _install.value = done
                ActivityLog.info("iso", "installed: ${done.files} files, ${done.bytes} bytes, modified image: ${done.modified}, " +
                    "${(System.currentTimeMillis() - started) / 1000} s")
                say(str(R.string.msg_data_ready))
            } catch (e: CancellationException) {
                ActivityLog.warn("iso", "cancelled at: $step")
                withContext(Dispatchers.IO) { installer.uninstall() }
                _install.value = InstallState.NotInstalled
                throw e
            } catch (e: GameDataInstaller.Stop) {
                val why = e.message ?: str(R.string.msg_error)
                ActivityLog.fail("iso", "refused at \"$step\": $why")
                _install.value = InstallState.Failed(why)
                withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
            } catch (e: Exception) {
                val why = str(R.string.msg_iso_read_error, e.message ?: e.javaClass.simpleName)
                ActivityLog.fail("iso", "failed at \"$step\"", e)
                _install.value = InstallState.Failed(why)
                withContext(Dispatchers.IO) { failed(R.string.fail_iso_title, why) }
            }
        }
    }

    fun cancelInstall() {
        installJob?.cancel()
    }

    fun removeGameData() = viewModelScope.launch(Dispatchers.IO) {
        ActivityLog.info("iso", "game data removed by the player")
        installer.uninstall()
        _install.value = InstallState.NotInstalled
    }

    fun dismissInstallError() {
        if (_install.value is InstallState.Failed) _install.value = installer.currentState()
    }

    // ---- texture packs

    fun importTexturePack(uri: Uri) = work(str(R.string.busy_import_pack)) {
        try {
            ActivityLog.info("textures", "import: ${ActivityLog.describe(resolver, uri)}")
            val p = packs.import(uri) { setDetail(it) }
            _packs.value = packs.list()
            ActivityLog.info("textures", "installed: ${p.name}, ${p.textures} textures")
            say(str(R.string.msg_pack_installed, p.name, p.textures))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            texFailed(e)
        }
    }

    fun setPackEnabled(pack: TexturePack, on: Boolean) = work(str(if (on) R.string.busy_pack_on else R.string.busy_pack_off)) {
        ActivityLog.info("textures", "${pack.name}: ${if (on) "on" else "off"}")
        packs.setEnabled(pack, on)
        _packs.value = packs.list()
    }

    fun deletePack(pack: TexturePack) = work(str(R.string.busy_pack_remove)) {
        ActivityLog.info("textures", "removed: ${pack.name}")
        packs.delete(pack)
        _packs.value = packs.list()
        say(str(R.string.msg_pack_removed, pack.name))
    }

    private val _catalog = MutableStateFlow<CatalogState>(CatalogState.Loading)
    val catalog: StateFlow<CatalogState> = _catalog.asStateFlow()

    fun loadCatalog() {
        _catalog.value = CatalogState.Loading
        viewModelScope.launch {
            _catalog.value = runCatching { CatalogState.Loaded(TextureCatalog.load()) }.getOrDefault(CatalogState.Failed)
        }
    }

    /** Downloads a texture pack (.zip, https) and installs it like one picked from the files. */
    fun downloadTexturePack(url: String, name: String?) {
        val u = url.trim()
        if (!u.startsWith("https://")) {
            say(str(R.string.err_https_only))
            return
        }
        work(str(R.string.busy_download_pack)) {
            paths.temp.mkdirs()
            val file = File(paths.temp, "download-${System.currentTimeMillis()}.zip")
            try {
              try {
                Net.download(u, file) { done, total ->
                    setDetail(str(R.string.progress_downloading, formatBytes(done)) + if (total > 0) " / ${formatBytes(total)}" else "")
                }
                ActivityLog.info("textures", "downloaded ${file.length()} bytes from $u")
                if (!Net.looksLikeZip(file)) throw IOException(str(R.string.err_download_not_zip))
                val label = name ?: u.substringBefore('?').substringAfterLast('/').removeSuffix(".zip").ifBlank { "Texture pack" }
                val p = packs.importFrom(label, { file.inputStream() }) { d -> setDetail(d) }
                _packs.value = packs.list()
                ActivityLog.info("textures", "installed: ${p.name}, ${p.textures} textures")
                say(str(R.string.msg_pack_installed, p.name, p.textures))
              } catch (e: CancellationException) {
                throw e
              } catch (e: Exception) {
                texFailed(e)
              }
            } finally {
                file.delete()
            }
        }
    }

    // ---- app updates (GitHub releases) & in-app changelog

    private val _update = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val update: StateFlow<UpdateState> = _update.asStateFlow()
    private val _whatsNew = MutableStateFlow<Pair<String, String>?>(null)
    /** Post-update / on-demand changelog modal: (version, markdown notes). */
    val whatsNew: StateFlow<Pair<String, String>?> = _whatsNew.asStateFlow()
    private var updateFile: File? = null
    private var updateJob: Job? = null

    private fun appLang(): String = runCatching {
        getApplication<Application>().resources.configuration.locales[0].language
    }.getOrDefault(java.util.Locale.getDefault().language)

    // (after the state above: properties are set up in order, and this reads _update)
    init {
        checkWhatsNew()
        checkForUpdate(manual = false)
    }

    /** Shows the bundled changelog once right after upgrading to a new version (even if installed manually or from v0.2.0-beta). */
    private fun checkWhatsNew() {
        val app = getApplication<Application>()
        val prefs = app.getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
        val seen = prefs.getString("seen_changelog_version", null)
        if (seen == BuildConfig.VERSION_NAME) return
        viewModelScope.launch(Dispatchers.IO) {
            val notes = AppUpdates.loadBundledNotes(app, BuildConfig.VERSION_NAME, appLang())
            if (notes.isNotBlank()) {
                _whatsNew.value = BuildConfig.VERSION_NAME to notes
            } else {
                prefs.edit().putString("seen_changelog_version", BuildConfig.VERSION_NAME).apply()
            }
        }
    }

    fun dismissWhatsNew() {
        _whatsNew.value = null
        getApplication<Application>().getSharedPreferences("ui", android.content.Context.MODE_PRIVATE)
            .edit().putString("seen_changelog_version", BuildConfig.VERSION_NAME).apply()
    }

    /** Opens the current version's localized changelog on demand (from More -> About). */
    fun openCurrentChangelog() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val notes = AppUpdates.loadBundledNotes(app, BuildConfig.VERSION_NAME, appLang())
                .ifBlank { str(R.string.update_changelog_empty) }
            _whatsNew.value = BuildConfig.VERSION_NAME to notes
        }
    }

    /** Looks for a newer version. At start it only speaks up when there is one; from About it also says "up to date". */
    fun checkForUpdate(manual: Boolean) {
        if (_update.value !is UpdateState.Idle) return
        _update.value = UpdateState.Checking
        viewModelScope.launch {
            val r = runCatching { AppUpdates.check(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, appLang()) }
            val info = r.getOrNull()
            r.exceptionOrNull()?.let { ActivityLog.warn("update", "check failed: ${it.javaClass.simpleName}: ${it.message}") }
            if (info != null) ActivityLog.info("update", "available: ${info.version} (notes ${info.notes.length} chars, size ${info.size})")
            _update.value = if (info != null) UpdateState.Available(info) else UpdateState.Idle
            if (manual && info == null) say(str(if (r.isSuccess) R.string.update_none else R.string.update_check_failed))
            // Always show the in-app UpdateDialog with the full changelog first so every player sees what changed
            // before downloading/installing (never silently skip the changelog on Wi-Fi).
        }
    }

    fun dismissUpdate() {
        if (_update.value is UpdateState.Available || _update.value is UpdateState.NeedPermission) _update.value = UpdateState.Idle
    }

    fun cancelUpdate() {
        updateJob?.cancel()
        _update.value = UpdateState.Idle
    }

    fun startUpdate() {
        val info = (_update.value as? UpdateState.Available)?.info ?: return
        val app = getApplication<Application>()
        updateJob = viewModelScope.launch {
            _update.value = UpdateState.Downloading(info, 0, info.size)
            ActivityLog.info("update", "download: ${info.apkUrl}")
            try {
                val dir = File(app.cacheDir, "updates").apply { deleteRecursively(); mkdirs() }
                val f = File(dir, "HiddenLeaf-update.apk")
                Net.download(info.apkUrl, f) { d, t -> _update.value = UpdateState.Downloading(info, d, if (t > 0) t else info.size) }
                val pm = app.packageManager
                @Suppress("DEPRECATION")
                val pkgInfo = pm.getPackageArchiveInfo(f.path, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                if (pkgInfo == null || pkgInfo.packageName != app.packageName) throw IOException(str(R.string.update_bad_apk))
                // Verify versionCode is >= installed version so Android always installs in place (never forces uninstall)
                val apkCode = pkgInfo.longVersionCode
                if (apkCode < BuildConfig.VERSION_CODE.toLong()) {
                    throw IOException(str(R.string.update_older_apk, BuildConfig.VERSION_NAME))
                }
                // Verify signing certificate matches the installed app so in-place upgrade succeeds cleanly
                val curSigs = runCatching {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                        .signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
                }.getOrDefault(emptyList())
                val newSigs = pkgInfo.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
                if (curSigs.isNotEmpty() && newSigs.isNotEmpty() && curSigs.none { c -> newSigs.any { n -> c.contentEquals(n) } }) {
                    throw IOException(str(R.string.update_sig_mismatch))
                }
                updateFile = f
                ActivityLog.info("update", "downloaded ${f.length()} bytes (versionCode $apkCode, sig verified)")
                installUpdate(info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _update.value = UpdateState.Idle
                ActivityLog.fail("update", "failed", e)
                withContext(Dispatchers.IO) { failed(R.string.fail_update_title, str(R.string.update_failed, e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    /** Hands the APK to the system installer, or asks first for the "install unknown apps" permission. */
    private fun installUpdate(info: com.dfdx047.hiddenleaf.data.UpdateInfo) {
        val app = getApplication<Application>()
        val f = updateFile ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            _update.value = UpdateState.NeedPermission(info)
            return
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        _update.value = UpdateState.Idle
    }

    fun openInstallPermission() {
        val app = getApplication<Application>()
        app.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Back from the settings screen: if the permission is on now, the install goes ahead. */
    fun resumeUpdate() {
        val s = _update.value
        if (s is UpdateState.NeedPermission && getApplication<Application>().packageManager.canRequestPackageInstalls()) installUpdate(s.info)
    }

    // ---- mods (over the base game)

    /** Imports a mod from the ISO of the game with the mod applied: only the files that differ from the base are kept. */
    fun importModIso(uri: Uri) = work(str(R.string.busy_import_mods), R.string.fail_mod_title) {
        if (_install.value !is InstallState.Installed) throw IOException(str(R.string.msg_install_first))
        ActivityLog.info("mods", "import: ${ActivityLog.describe(resolver, uri)}")
        val pfd = installer.openBase() ?: throw IOException(str(R.string.err_base_gone))
        pfd.use {
            val base = IsoImage(java.io.FileInputStream(pfd.fileDescriptor).channel)
            base.use {
                val m = mods.importIso(uri, base) { setDetail(it) }
                ActivityLog.info("mods", "added: ${m.name} (${m.id}), ${m.files} files, ${m.bytes} bytes, code ${m.changesCode}, pack ${m.pack}")
                refreshMods()
                say(str(R.string.msg_mod_added, m.name))
            }
        }
    }

    fun setModEnabled(mod: FileMod, on: Boolean) = work(str(R.string.busy_apply_mods), R.string.fail_mod_title) {
        ActivityLog.info("mods", "${mod.name}: ${if (on) "on" else "off"}")
        mods.setEnabled(mod, on)
        refreshMods()
    }

    fun moveMod(mod: FileMod, delta: Int) = work(str(R.string.busy_reorder_mods)) {
        mods.move(mod, delta)
        refreshMods()
    }

    fun deleteMod(mod: FileMod) = work(str(R.string.busy_remove_mod)) {
        ActivityLog.info("mods", "removed: ${mod.name}")
        mods.delete(mod)
        refreshMods()
        say(str(R.string.msg_mod_removed, mod.name))
    }

    private fun refreshMods() {
        _mods.value = mods.listMods()
    }

    // ---- settings

    fun setting(name: String, value: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            settings.set(name, value)
            _settings.value = settings.snapshot()
        }
    }

    fun setTheme(mode: ThemeMode) = ui.setTheme(mode)

    /** The app's language ("" = the system's), through Android's per-app language (13 and newer). */
    val canPickLanguage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun language(): String =
        if (canPickLanguage) getApplication<Application>().getSystemService(LocaleManager::class.java).applicationLocales.toLanguageTags()
        else ""

    fun setLanguage(tag: String) {
        if (canPickLanguage) {
            getApplication<Application>().getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        }
    }
    fun setDynamicColor(on: Boolean) = ui.setDynamic(on)

    // ---- launch

    /** Starts an offline game: clears any stale online/training session files so the engine never hangs on black screen waiting for a peer. */
    fun playOffline() {
        runCatching {
            val dir = File(paths.root, "online")
            File(dir, "session.txt").delete()
            File(dir, "training.txt").delete()
            File(dir, "training_ui.json").delete()
        }
        play()
    }

    fun play() {
        when {
            _install.value !is InstallState.Installed -> say(str(R.string.msg_install_first))
            !engineAvailable -> say(str(R.string.msg_no_engine))
            else -> ActivityLog.info("game", "started (renderer ${_settings.value[EngineSettings.RENDERER] ?: 0}, mods ${_mods.value.filter { it.enabled }.joinToString { it.id }.ifEmpty { "none" }})").let { getApplication<android.app.Application>().startActivity(
                android.content.Intent(getApplication(), com.dfdx047.hiddenleaf.engine.GameActivity::class.java)
                    .putExtra(com.dfdx047.hiddenleaf.engine.GameActivity.EXTRA_FRESH, true)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            ) }
        }
    }

    /** A "Play" icon for the home screen: it starts the game without opening the launcher (PlayShortcutActivity). */
    fun createPlayShortcut() {
        val app = getApplication<Application>()
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(app)) {
            say(str(R.string.shortcut_unsupported))
            return
        }
        val info = androidx.core.content.pm.ShortcutInfoCompat.Builder(app, "play-pinned")
            .setShortLabel(str(R.string.app_name))
            .setLongLabel(str(R.string.shortcut_play_long))
            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(app, R.mipmap.ic_launcher))
            .setIntent(
                android.content.Intent(app, com.dfdx047.hiddenleaf.PlayShortcutActivity::class.java)
                    .setAction(android.content.Intent.ACTION_VIEW),
            )
            .build()
        if (androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(app, info, null)) say(str(R.string.shortcut_asked))
    }

    // ---- helpers

    private fun str(id: Int, vararg args: Any): String = getApplication<Application>().getString(id, *args)

    private fun say(text: String) {
        _messages.tryEmit(text)
    }

    private fun setDetail(text: String) {
        _busy.value = _busy.value?.copy(detail = text)
    }

    private fun work(title: String, failTitle: Int = 0, block: suspend () -> Unit) {
        if (_busy.value != null) {
            say(str(R.string.msg_wait))
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            _busy.value = Busy(title)
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ActivityLog.fail("work", "\"$title\" failed", e)
                val why = e.message ?: "${str(R.string.msg_error)}: ${e.javaClass.simpleName}"
                if (failTitle != 0) failed(failTitle, why) else say(why)
            } finally {
                _busy.value = null
            }
        }
    }
}
