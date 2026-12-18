package eu.kanade.tachiyomi.extension.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.AnimeSourceFactory
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.source.anime.AnimeSourceAdapter
import eu.kanade.tachiyomi.util.lang.Hash
import eu.kanade.tachiyomi.util.storage.copyAndSetReadOnlyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.appGraph
import mihon.data.dalvik.DelegateLastClassLoaderCompat
import mihon.domain.extension.model.ContentWarning
import mihon.domain.extension.model.ExtensionStore
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException
import java.util.zip.CRC32

/**
 * Class that handles the loading of the extensions. Supports two kinds of extensions:
 *
 * 1. Shared extension: This extension is installed to the system with package
 * installer, so other variants of Tachiyomi and its forks can also use this extension.
 *
 * 2. Private extension: This extension is put inside private data directory of the
 * running app, so this extension can only be used by the running app and not shared
 * with other apps.
 *
 * When both kinds of extensions are installed with a same package name, shared
 * extension will be used unless the version codes are different. In that case the
 * one with higher version code will be used.
 */
internal object ExtensionLoader {

    private const val EXTENSION_FEATURE = "tachiyomi.extension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
    private const val METADATA_SOURCE_FACTORY = "tachiyomi.extension.factory"
    private const val METADATA_NSFW = "tachiyomi.extension.nsfw"

    private const val METADATA_NAME = "tachiyomix.name"
    private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"
    private const val METADATA_CONTENT_WARNING = "tachiyomix.contentWarning"

    private const val ANIME_EXTENSION_FEATURE = "tachiyomi.animeextension"
    private const val ANIME_METADATA_SOURCE_CLASS = "tachiyomi.animeextension.class"
    private const val ANIME_METADATA_SOURCE_FACTORY = "tachiyomi.animeextension.factory"
    private const val ANIME_METADATA_NSFW = "tachiyomi.animeextension.nsfw"

    private const val ANIME_METADATA_NAME = "aniyomix.name"
    private const val ANIME_METADATA_EXTENSION_LIB = "aniyomix.extensionLib"
    private const val ANIME_METADATA_CONTENT_WARNING = "aniyomix.contentWarning"

    private val SUPPORTED_LIB_VERSIONS = listOf(1.4, 1.6)
    private val ANIME_SUPPORTED_LIB_VERSIONS = listOf(12.0, 13.0, 14.0, 15.0, 16.0, 17.0)

    internal fun parseAnimeLibVersion(metaValue: Any?, versionName: String): Double? {
        val fromMeta = when (metaValue) {
            is Number -> metaValue.toDouble()
            is String -> metaValue.trim().toDoubleOrNull()
            else -> null
        }?.takeUnless { it == 0.0 }
        return fromMeta ?: versionName.substringBefore('.').toDoubleOrNull()
    }

    internal fun isSupportedAnimeLibVersion(libVersion: Double?): Boolean {
        return libVersion != null && libVersion in ANIME_SUPPORTED_LIB_VERSIONS
    }

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private const val PRIVATE_EXTENSION_EXTENSION = "ext"

    const val BUILTIN_COMIX_PKG = "eu.kanade.tachiyomi.extension.en.comix"
    private val PROTECTED_BUILTIN_EXTENSIONS = setOf(BUILTIN_COMIX_PKG)

    fun isProtectedBuiltIn(pkgName: String): Boolean = pkgName in PROTECTED_BUILTIN_EXTENSIONS

    private fun getPrivateExtensionDir(context: Context) = File(context.filesDir, "exts")

    fun installPrivateExtensionFile(context: Context, file: File, extension: PackageInfo) {
        check(isPackageAnExtension(extension)) { "${extension.packageName} isn't an extension" }
        check(!isProtectedBuiltIn(extension.packageName)) {
            "Built-in extension ${extension.packageName} cannot be replaced"
        }
        val currentExtension = getExtensionPackageInfoFromPkgName(context, extension.packageName)

        if (currentExtension != null) {
            check(
                PackageInfoCompat.getLongVersionCode(extension) >=
                    PackageInfoCompat.getLongVersionCode(currentExtension),
            ) { "The installed version is newer, and downgrading isn't allowed" }

            val extensionSignatures = getSignatures(extension)
            check(!extensionSignatures.isNullOrEmpty()) { "The extension isn't signed" }
            check(extensionSignatures.containsAll(getSignatures(currentExtension)!!)) {
                "It isn't signed with the same key as the installed extension"
            }
        }

        val target = File(getPrivateExtensionDir(context), "${extension.packageName}.$PRIVATE_EXTENSION_EXTENSION")
        val staged = File(target.parentFile, "${target.name}.part")
        try {
            file.copyAndSetReadOnlyTo(staged, overwrite = true)
            if (!staged.renameTo(target)) throw IOException("Unable to replace ${target.name}")
        } finally {
            staged.delete()
        }
        if (currentExtension != null) {
            ExtensionInstallReceiver.notifyReplaced(context, extension.packageName)
        } else {
            ExtensionInstallReceiver.notifyAdded(context, extension.packageName)
        }
    }

    fun uninstallPrivateExtension(context: Context, pkgName: String) {
        if (isProtectedBuiltIn(pkgName)) return
        File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION").delete()
    }

    private fun getBundledExtensionPackageNames(context: Context): Set<String> {
        return try {
            context.assets.list("extensions")
                ?.asSequence()
                ?.filter { it.endsWith(".$PRIVATE_EXTENSION_EXTENSION") }
                ?.map { it.removeSuffix(".$PRIVATE_EXTENSION_EXTENSION") }
                ?.toSet()
                .orEmpty()
        } catch (_: Exception) {
            emptySet()
        }
    }

    fun installBundledExtensions(context: Context): Set<String> {
        val assetManager = context.assets
        val extsDir = getPrivateExtensionDir(context)
        extsDir.mkdirs()
        val bundledPkgNames = mutableSetOf<String>()
        try {
            val bundled = assetManager.list("extensions") ?: return emptySet()
            for (fileName in bundled) {
                if (!fileName.endsWith(".$PRIVATE_EXTENSION_EXTENSION")) continue
                bundledPkgNames += fileName.removeSuffix(".$PRIVATE_EXTENSION_EXTENSION")
                val target = File(extsDir, fileName)
                val assetBytes = assetManager.open("extensions/$fileName").use { it.readBytes() }
                val needsExtract = if (!target.exists() || target.length() != assetBytes.size.toLong()) {
                    true
                } else {
                    val existingCrc = CRC32().apply { update(target.readBytes()) }.value
                    val assetCrc = CRC32().apply { update(assetBytes) }.value
                    existingCrc != assetCrc
                }
                if (needsExtract) {
                    val temp = File(extsDir, "$fileName.part")
                    temp.outputStream().use { output -> output.write(assetBytes) }
                    temp.setReadOnly()
                    if (!temp.renameTo(target)) {
                        target.delete()
                        temp.renameTo(target)
                    }
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to extract bundled extensions" }
        }
        ensureComixMirrors(context)
        return bundledPkgNames
    }

    private fun ensureComixMirrors(context: Context) {
        val prefs = context.getSharedPreferences(COMIX_PREFS_NAME, Context.MODE_PRIVATE)
        val existing = prefs.getString("fetchedMirrors", null)
        val hasStaleMirror = existing == null ||
            existing.contains("comix.to") ||
            !existing.contains("comix.li") ||
            !existing.contains("comix.st") ||
            !existing.contains("comix.ws")
        if (!hasStaleMirror) return

        val editor = prefs.edit()
            .putString("fetchedMirrors", COMIX_MIRRORS)
        val preferredIndex = prefs.getString("preferred_mirror", null)?.toIntOrNull()
        if (preferredIndex == null || preferredIndex !in 0..2 || existing?.contains("comix.to") == true) {
            editor.putString("preferred_mirror", "0")
        }
        editor.apply()
    }

    private const val COMIX_PREFS_NAME = "source_7537715367149829912"
    private const val COMIX_MIRRORS = "https://comix.li,https://comix.st,https://comix.ws"

    fun getArchivePackageInfo(context: Context, file: File): PackageInfo? {
        return context.packageManager.getPackageArchiveInfo(file.absolutePath, PACKAGE_FLAGS)
    }

    /**
     * Return a list of all the available extensions initialized concurrently.
     *
     * @param context The application context.
     * @param alreadyLoaded Extensions loaded by an earlier call. Any of these whose apk is unchanged
     * and which still passes every check is returned as is, so its sources keep working and its
     * update status survives. Pass nothing to load every extension from scratch.
     */
    suspend fun loadExtensions(
        context: Context,
        alreadyLoaded: Map<String, Extension.Loaded> = emptyMap(),
    ): List<Extension.Installed> {
        val bundledPkgNames = installBundledExtensions(context)
        val trustExtension = context.appGraph.trustExtension
        val sourcePreferences = context.appGraph.sourcePreferences
        val stores = context.appGraph.extensionStoreRepository.getAllAsFlow().first()
        val enabledContentWarnings = sourcePreferences.enabledContentWarnings.get()
        val applyContentWarningsToInstalled = sourcePreferences.applyContentWarningsToInstalled.get()

        val pkgManager = context.packageManager

        val installedPkgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pkgManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
        } else {
            pkgManager.getInstalledPackages(PACKAGE_FLAGS)
        }

        val sharedExtPkgs = installedPkgs
            .asSequence()
            .filter { isPackageAnExtension(it) }
            .map { ExtensionInfo(packageInfo = it, isShared = true) }

        val privateExtPkgs = getPrivateExtensionDir(context)
            .listFiles()
            ?.asSequence()
            ?.filter { it.isFile && it.extension == PRIVATE_EXTENSION_EXTENSION }
            ?.mapNotNull {
                // Just in case, since Android 14+ requires them to be read-only
                if (it.canWrite()) {
                    it.setReadOnly()
                }

                val path = it.absolutePath
                pkgManager.getPackageArchiveInfo(path, PACKAGE_FLAGS)
                    ?.also { pkg -> pkg.applicationInfo?.fixBasePaths(path) }
            }
            ?.filter { isPackageAnExtension(it) }
            ?.map { ExtensionInfo(packageInfo = it, isShared = false) }
            ?.toList()
            .orEmpty()
        val privateExtPkgsByName = privateExtPkgs.groupBy { it.packageInfo.packageName }

        val extPkgs = (sharedExtPkgs + privateExtPkgs)
            // Remove duplicates. Shared takes priority than private by default
            .distinctBy { it.packageInfo.packageName }
            // Compare version number, preferring bundled extensions when versions match
            .mapNotNull { sharedPkg ->
                val pkgName = sharedPkg.packageInfo.packageName
                val privatePkg = privateExtPkgsByName[pkgName]?.singleOrNull()
                selectExtensionPackage(
                    shared = sharedPkg,
                    private = privatePkg,
                    preferPrivate = pkgName in bundledPkgNames,
                    forcePrivate = isProtectedBuiltIn(pkgName),
                )
            }
            .toList()

        if (extPkgs.isEmpty()) return emptyList()

        // Load each extension concurrently and wait for completion
        return withContext(Dispatchers.IO) {
            extPkgs
                .map {
                    async {
                        loadExtensionCatching(
                            context = context,
                            extensionInfo = it,
                            trustExtension = trustExtension,
                            stores = stores,
                            enabledContentWarnings = enabledContentWarnings,
                            applyContentWarningsToInstalled = applyContentWarningsToInstalled,
                            alreadyLoaded = alreadyLoaded[it.packageInfo.packageName],
                        )
                    }
                }
                .awaitAll()
        }
    }

    /**
     * Attempts to load an extension from the given package name. It checks if the extension
     * contains the required feature flag before trying to load it.
     */
    suspend fun loadExtensionFromPkgName(context: Context, pkgName: String): Extension.Installed? {
        val extensionPackage = getExtensionInfoFromPkgName(context, pkgName)
        if (extensionPackage == null) {
            logcat(LogPriority.ERROR) { "Extension package is not found ($pkgName)" }
            return null
        }

        val sourcePreferences = context.appGraph.sourcePreferences
        return loadExtensionCatching(
            context = context,
            extensionInfo = extensionPackage,
            trustExtension = context.appGraph.trustExtension,
            stores = context.appGraph.extensionStoreRepository.getAll(),
            enabledContentWarnings = sourcePreferences.enabledContentWarnings.get(),
            applyContentWarningsToInstalled = sourcePreferences.applyContentWarningsToInstalled.get(),
        )
    }

    fun getExtensionPackageInfoFromPkgName(context: Context, pkgName: String): PackageInfo? {
        return getExtensionInfoFromPkgName(context, pkgName)?.packageInfo
    }

    private fun getExtensionInfoFromPkgName(context: Context, pkgName: String): ExtensionInfo? {
        val privateExtensionFile = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION")
        val privatePkg = if (privateExtensionFile.isFile) {
            context.packageManager.getPackageArchiveInfo(privateExtensionFile.absolutePath, PACKAGE_FLAGS)
                ?.takeIf { isPackageAnExtension(it) }
                ?.let {
                    it.applicationInfo?.fixBasePaths(privateExtensionFile.absolutePath)
                    ExtensionInfo(
                        packageInfo = it,
                        isShared = false,
                    )
                }
        } else {
            null
        }

        val sharedPkg = try {
            context.packageManager.getPackageInfo(pkgName, PACKAGE_FLAGS)
                .takeIf { isPackageAnExtension(it) }
                ?.let {
                    ExtensionInfo(
                        packageInfo = it,
                        isShared = true,
                    )
                }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        return selectExtensionPackage(
            shared = sharedPkg,
            private = privatePkg,
            preferPrivate = pkgName in getBundledExtensionPackageNames(context),
            forcePrivate = isProtectedBuiltIn(pkgName),
        )
    }

    /**
     * [loadExtension] reports the failures it knows how to name, but an apk can be malformed in
     * ways it doesn't check for. Keep anything unforeseen to the extension that caused it instead of
     * letting it take down the load of every other extension.
     */
    private suspend fun loadExtensionCatching(
        context: Context,
        extensionInfo: ExtensionInfo,
        trustExtension: TrustExtension,
        stores: List<ExtensionStore>,
        enabledContentWarnings: Set<ContentWarning>,
        applyContentWarningsToInstalled: Boolean,
        alreadyLoaded: Extension.Loaded? = null,
    ): Extension.Installed {
        return try {
            loadExtension(
                context = context,
                extensionInfo = extensionInfo,
                trustExtension = trustExtension,
                stores = stores,
                enabledContentWarnings = enabledContentWarnings,
                applyContentWarningsToInstalled = applyContentWarningsToInstalled,
                alreadyLoaded = alreadyLoaded,
            )
        } catch (e: Throwable) {
            val pkgInfo = extensionInfo.packageInfo
            logcat(LogPriority.ERROR, e) { "Extension load error: ${pkgInfo.packageName}" }
            val signatures = getSignatures(pkgInfo).orEmpty()
            Extension.NotLoaded(
                name = pkgInfo.packageName,
                pkgName = pkgInfo.packageName,
                versionName = pkgInfo.versionName.orEmpty(),
                versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo),
                isShared = extensionInfo.isShared,
                contentWarning = ContentWarning.SAFE,
                signatures = signatures,
                store = stores.firstOrNull { store ->
                    signatures.any { it.equals(store.signingKey, ignoreCase = true) }
                },
                reason = Extension.NotLoaded.Reason.Failed(e.rootMessage, e.stackTraceToString()),
            )
        }
    }

    /**
     * Loads an extension
     *
     * @param context The application context.
     * @param extensionInfo The extension to load.
     */
    private suspend fun loadExtension(
        context: Context,
        extensionInfo: ExtensionInfo,
        trustExtension: TrustExtension,
        stores: List<ExtensionStore>,
        enabledContentWarnings: Set<ContentWarning>,
        applyContentWarningsToInstalled: Boolean,
        alreadyLoaded: Extension.Loaded? = null,
    ): Extension.Installed {
        val pkgManager = context.packageManager
        val pkgInfo = extensionInfo.packageInfo
        val appInfo = pkgInfo.applicationInfo
        val metaData = appInfo?.metaData
        val pkgName = pkgInfo.packageName
        val isAnime = isAnimeExtension(pkgInfo)

        val extName = if (isAnime) {
            metaData?.getString(ANIME_METADATA_NAME)
                ?: appInfo?.let { pkgManager.getApplicationLabel(it).toString().substringAfter("Aniyomi: ") }
                ?: pkgName
        } else {
            metaData?.getString(METADATA_NAME)
                ?: appInfo?.let { pkgManager.getApplicationLabel(it).toString().substringAfter("Tachiyomi: ") }
                ?: pkgName
        }
        val versionName = pkgInfo.versionName
        val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)
        val signatures = getSignatures(pkgInfo).orEmpty()
        val store = stores.firstOrNull { store ->
            signatures.any { it.equals(store.signingKey, ignoreCase = true) }
        }
        val contentWarning = when {
            metaData == null -> ContentWarning.SAFE
            isAnime -> {
                when {
                    metaData.containsKey(ANIME_METADATA_CONTENT_WARNING) -> {
                        when (metaData.intValue(ANIME_METADATA_CONTENT_WARNING)) {
                            1 -> ContentWarning.MIXED
                            2 -> ContentWarning.NSFW
                            else -> ContentWarning.SAFE
                        }
                    }
                    metaData.intValue(ANIME_METADATA_NSFW) == 1 -> ContentWarning.NSFW
                    else -> ContentWarning.SAFE
                }
            }
            metaData.containsKey(METADATA_CONTENT_WARNING) -> {
                when (metaData.getInt(METADATA_CONTENT_WARNING)) {
                    1 -> ContentWarning.MIXED
                    2 -> ContentWarning.NSFW
                    else -> ContentWarning.SAFE
                }
            }
            metaData.getInt(METADATA_NSFW) == 1 -> ContentWarning.NSFW
            else -> ContentWarning.SAFE
        }

        fun notLoaded(
            reason: Extension.NotLoaded.Reason,
            libVersion: Double? = null,
        ) = Extension.NotLoaded(
            name = extName,
            pkgName = pkgName,
            versionName = versionName.orEmpty(),
            versionCode = versionCode,
            isShared = extensionInfo.isShared,
            contentWarning = contentWarning,
            signatures = signatures,
            store = store,
            libVersion = libVersion,
            reason = reason,
        )

        if (appInfo == null || metaData == null) {
            logcat(LogPriority.WARN) { "Missing application info for extension $extName" }
            return notLoaded(Extension.NotLoaded.Reason.Malformed)
        }

        if (versionName.isNullOrEmpty()) {
            logcat(LogPriority.WARN) { "Missing versionName for extension $extName" }
            return notLoaded(Extension.NotLoaded.Reason.Malformed)
        }

        // Validate lib version
        val libVersion = if (isAnime) {
            @Suppress("DEPRECATION")
            parseAnimeLibVersion(metaData.get(ANIME_METADATA_EXTENSION_LIB), versionName)
        } else {
            metaData.getFloat(METADATA_EXTENSION_LIB)
                .takeUnless { it == 0.0f }
                ?.toString()
                ?.toDouble()
                ?: versionName.substringBeforeLast('.').toDoubleOrNull()
        }
        val libSupported = if (isAnime) {
            isSupportedAnimeLibVersion(libVersion)
        } else {
            libVersion != null && libVersion in SUPPORTED_LIB_VERSIONS
        }
        if (libVersion == null || !libSupported) {
            val supportedLibVersions = if (isAnime) ANIME_SUPPORTED_LIB_VERSIONS else SUPPORTED_LIB_VERSIONS
            logcat(LogPriority.WARN) {
                "Lib version is $libVersion, while only version(s) ${supportedLibVersions.joinToString()} are supported"
            }
            return notLoaded(Extension.NotLoaded.Reason.UnsupportedLibVersion, libVersion)
        }

        if (signatures.isEmpty()) {
            if (!trustExtension.isTrusted(pkgInfo, signatures, stores)) {
                logcat(LogPriority.WARN) { "Package $pkgName isn't signed" }
                return notLoaded(Extension.NotLoaded.Reason.Unsigned, libVersion)
            }
        } else if (!trustExtension.isTrusted(pkgInfo, signatures, stores)) {
            logcat(LogPriority.WARN) { "Extension $pkgName isn't trusted" }
            return notLoaded(Extension.NotLoaded.Reason.Untrusted(signatures.last()), libVersion)
        }

        if (!isProtectedBuiltIn(pkgName) && applyContentWarningsToInstalled &&
            contentWarning !in enabledContentWarnings
        ) {
            logcat(LogPriority.WARN) { "Extension $pkgName with $contentWarning not allowed" }
            return notLoaded(Extension.NotLoaded.Reason.Filtered, libVersion)
        }

        // Everything above is cheap to check again, everything below isn't. Nothing about this apk
        // changed and it still passes, so keep the sources that are already registered for it.
        if (alreadyLoaded != null &&
            alreadyLoaded.versionCode == versionCode &&
            alreadyLoaded.isShared == extensionInfo.isShared
        ) {
            return alreadyLoaded.copy(store = store)
        }

        val classLoader = try {
            DelegateLastClassLoaderCompat(appInfo.sourceDir, appInfo.nativeLibraryDir, context.classLoader)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Extension load error: $extName ($pkgName)" }
            return notLoaded(Extension.NotLoaded.Reason.Failed(e.rootMessage, e.stackTraceToString()), libVersion)
        }

        val sourceClasses = metaData.getString(
            if (isAnime) ANIME_METADATA_SOURCE_CLASS else METADATA_SOURCE_CLASS,
        )
        if (sourceClasses.isNullOrBlank()) {
            logcat(LogPriority.WARN) { "Missing source class for extension $extName" }
            return notLoaded(Extension.NotLoaded.Reason.Malformed, libVersion)
        }

        val sources = sourceClasses
            .split(";")
            .map {
                val sourceClass = it.trim()
                if (sourceClass.startsWith(".")) {
                    pkgInfo.packageName + sourceClass
                } else {
                    sourceClass
                }
            }
            .flatMap {
                try {
                    when (val obj = Class.forName(it, false, classLoader).getDeclaredConstructor().newInstance()) {
                        is AnimeSource -> listOf(AnimeSourceAdapter.create(obj))
                        is AnimeSourceFactory -> obj.createSources().map { source -> AnimeSourceAdapter.create(source) }
                        is Source -> listOf(obj)
                        is SourceFactory -> obj.createSources()
                        else -> throw Exception("Unknown source class type: ${obj.javaClass}")
                    }
                } catch (e: Throwable) {
                    logcat(LogPriority.ERROR, e) { "Extension load error: $extName ($it)" }
                    return notLoaded(
                        Extension.NotLoaded.Reason.Failed(e.rootMessage, e.stackTraceToString()),
                        libVersion,
                    )
                }
            }

        val langs = sources.map { it.lang }.toSet()
        val lang = when (langs.size) {
            0 -> ""
            1 -> langs.first()
            else -> "all"
        }

        return Extension.Loaded(
            name = extName,
            pkgName = pkgName,
            versionName = versionName,
            versionCode = versionCode,
            libVersion = libVersion,
            lang = lang,
            contentWarning = contentWarning,
            sources = sources,
            pkgFactory = metaData.getString(
                if (isAnime) ANIME_METADATA_SOURCE_FACTORY else METADATA_SOURCE_FACTORY,
            ),
            isShared = extensionInfo.isShared,
            signatures = signatures,
            store = store,
        )
    }

    /**
     * Choose which extension package to use based on version code
     *
     * @param shared extension installed to system
     * @param private extension installed to data directory
     */
    private fun selectExtensionPackage(
        shared: ExtensionInfo?,
        private: ExtensionInfo?,
        preferPrivate: Boolean = false,
        forcePrivate: Boolean = false,
    ): ExtensionInfo? {
        if (forcePrivate && private != null) return private
        when {
            private == null && shared != null -> return shared
            shared == null && private != null -> return private
            shared == null && private == null -> return null
        }

        val sharedVersion = PackageInfoCompat.getLongVersionCode(shared!!.packageInfo)
        val privateVersion = PackageInfoCompat.getLongVersionCode(private!!.packageInfo)
        return when {
            preferPrivate && privateVersion >= sharedVersion -> private
            sharedVersion >= privateVersion -> shared
            else -> private
        }
    }

    /**
     * Returns true if the given package is an extension.
     *
     * @param pkgInfo The package info of the application.
     */
    private fun isPackageAnExtension(pkgInfo: PackageInfo): Boolean {
        return pkgInfo.reqFeatures.orEmpty().any {
            it.name == EXTENSION_FEATURE || it.name == ANIME_EXTENSION_FEATURE
        }
    }

    private fun isAnimeExtension(pkgInfo: PackageInfo): Boolean {
        return pkgInfo.reqFeatures.orEmpty().any { it.name == ANIME_EXTENSION_FEATURE }
    }

    /**
     * Returns the signatures of the package or null if it's not signed.
     *
     * @param pkgInfo The package info of the application.
     * @return List SHA256 digest of the signatures
     */
    fun getSignatures(pkgInfo: PackageInfo): List<String>? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            when {
                signingInfo == null -> null
                signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                else -> signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        }
            ?.map { Hash.sha256(it.toByteArray()) }
            ?.toList()
    }

    /**
     * On Android 13+ the ApplicationInfo generated by getPackageArchiveInfo doesn't
     * have sourceDir which breaks assets loading (used for getting icon here).
     */
    private fun ApplicationInfo.fixBasePaths(apkPath: String) {
        if (sourceDir == null) {
            sourceDir = apkPath
        }
        if (publicSourceDir == null) {
            publicSourceDir = apkPath
        }
    }

    private data class ExtensionInfo(
        val packageInfo: PackageInfo,
        val isShared: Boolean,
    )
}

/**
 * The message of the deepest cause, which is the one that actually says what went wrong.
 */
private val Throwable.rootMessage: String
    get() {
        val root = generateSequence(this) { it.cause }.last()
        return listOfNotNull(root::class.simpleName, root.message).joinToString(": ")
    }

/**
 * Manifest metadata can be stored as a string or a number depending on how the extension was
 * built, so accept both instead of letting [Bundle.getInt] throw on a valid apk.
 */
private fun Bundle.intValue(key: String): Int? {
    return when (val value = get(key)) {
        is Int -> value
        is Number -> value.toInt()
        is String -> value.toIntOrNull()
        else -> null
    }
}
