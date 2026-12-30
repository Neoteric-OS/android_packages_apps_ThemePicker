/*
 * SPDX-FileCopyrightText: Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.customization.picker.font.data.repository

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.fonts.SystemFonts
import android.os.UserHandle
import android.util.Log
import com.android.customization.model.ResourceConstants
import com.android.customization.model.ResourceConstants.ANDROID_PACKAGE
import com.android.customization.model.ResourceConstants.CONFIG_BODY_FONT_FAMILY
import com.android.customization.model.ResourceConstants.CONFIG_HEADLINE_FONT_FAMILY
import com.android.customization.model.ResourceConstants.OVERLAY_CATEGORY_FONT
import com.android.customization.model.ResourceConstants.THEME_SETTING
import com.android.customization.model.theme.OverlayManagerCompat
import com.android.systemui.shared.settings.data.repository.SecureSettingsRepository
import com.android.themepicker.R
import com.android.wallpaper.picker.di.modules.BackgroundDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** [key] is the overlay package name, or [DEFAULT_KEY] for the system default font. */
data class FontOptionModel(
    val key: String,
    val title: String,
    val headlineFont: Typeface,
    val bodyFont: Typeface,
    val headlineFontFeatureSettings: String? = null,
    val variableRoleFonts: Map<String, Typeface> = emptyMap(),
)

@Singleton
class FontRepository
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val secureSettingsRepository: SecureSettingsRepository,
    @BackgroundDispatcher private val bgDispatcher: CoroutineDispatcher,
) {

    val fontOptions: Flow<List<FontOptionModel>> =
        flow { emit(loadOptions()) }.flowOn(bgDispatcher)

    val selectedFontKey: Flow<String> =
        secureSettingsRepository.stringSetting(THEME_SETTING).map {
            parseOverlays(it)?.optString(OVERLAY_CATEGORY_FONT).orEmpty()
        }

    suspend fun applyFont(key: String) =
        withContext(bgDispatcher) {
            val json =
                parseOverlays(secureSettingsRepository.getString(THEME_SETTING)) ?: JSONObject()
            json.remove(OVERLAY_CATEGORY_FONT)
            if (key != DEFAULT_KEY) json.put(OVERLAY_CATEGORY_FONT, key)
            secureSettingsRepository.setString(THEME_SETTING, json.toString())
        }

    private fun parseOverlays(value: String?): JSONObject? =
        try {
            JSONObject(value ?: "{}")
        } catch (e: JSONException) {
            Log.e(TAG, "Failed to parse $THEME_SETTING", e)
            null
        }

    private fun loadOptions(): List<FontOptionModel> {
        val pm = context.packageManager
        val system = Resources.getSystem()
        val fontIndex = SystemFontIndex.load()
        val default =
            buildOption(
                key = DEFAULT_KEY,
                title = context.getString(R.string.default_theme_title),
                res = system,
                pkg = ANDROID_PACKAGE,
                fontIndex = fontIndex,
            )
        val overlays =
            OverlayManagerCompat(context)
                .getOverlayPackagesForCategory(
                    OVERLAY_CATEGORY_FONT,
                    UserHandle.myUserId(),
                    *ResourceConstants.getPackagesToOverlay(context),
                )
                .mapNotNull { pkg ->
                    try {
                        val res = pm.getResourcesForApplication(pkg)
                        buildOption(
                            key = pkg,
                            title = pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString(),
                            res = res,
                            pkg = pkg,
                            fontIndex = fontIndex,
                        )
                    } catch (e: Exception) {
                        Log.w(TAG, "Couldn't load font overlay $pkg, skipping", e)
                        null
                    }
                }
                .sortedBy { it.title.lowercase() }
        return listOf(default) + overlays
    }

    private fun buildOption(
        key: String,
        title: String,
        res: Resources,
        pkg: String,
        fontIndex: SystemFontIndex,
    ): FontOptionModel {
        val headlineName =
            res.getString(res.getIdentifier(CONFIG_HEADLINE_FONT_FAMILY, "string", pkg))
                .ifEmpty { DEFAULT_FONT_FAMILY }
        val bodyName =
            res.getString(res.getIdentifier(CONFIG_BODY_FONT_FAMILY, "string", pkg))
                .ifEmpty { DEFAULT_FONT_FAMILY }
        val featureSettings = res.optionalString(pkg, CONFIG_HEADLINE_FONT_FEATURE_SETTINGS)
        return FontOptionModel(
            key = key,
            title = title,
            headlineFont = fontIndex.resolveTypeface(headlineName),
            bodyFont = fontIndex.resolveTypeface(bodyName),
            headlineFontFeatureSettings = featureSettings,
            variableRoleFonts = fontIndex.resolveVariableRoles(headlineName, bodyName),
        )
    }

    private fun Resources.optionalString(pkg: String, name: String): String? {
        val id = getIdentifier(name, "string", pkg)
        if (id == 0) return null
        return getString(id).takeIf { it.isNotEmpty() }
    }

    private data class FontFileIdentity(val path: String, val ttcIndex: Int)

    /**
     * Resolves un-overridden system fonts directly from [Typeface.getSystemFontMap] so font
     * previews are not hijacked by runtime font overrides, and matches installed Expressive
     * `variable-*` presets by primary font file identity.
     */
    private class SystemFontIndex(
        private val systemFontMap: Map<String, Typeface>,
        private val primaryFontsByFamily: Map<String, Set<FontFileIdentity>>,
        private val firstFontByFamily: Map<String, FontFileIdentity>,
        private val aliases: Map<String, String>,
    ) {
        fun resolveTypeface(familyName: String): Typeface {
            if (systemFontMap.isEmpty()) {
                return Typeface.create(familyName, Typeface.NORMAL)
            }
            return systemFontMap[familyName]
                ?: systemFontMap[DEFAULT_FONT_FAMILY]
                ?: Typeface.DEFAULT
        }

        fun resolveVariableRoles(
            headlineFamilyName: String,
            bodyFamilyName: String,
        ): Map<String, Typeface> {
            if (systemFontMap.isEmpty()) return emptyMap()
            val headlineIdentities = primaryFontsOf(headlineFamilyName)
            val bodyIdentities = primaryFontsOf(bodyFamilyName)
            return buildMap {
                for ((roleName, isHeadline) in VARIABLE_ROLES) {
                    val preset = systemFontMap[roleName] ?: continue
                    val target = firstFontOf(roleName) ?: continue
                    val baseIdentities = if (isHeadline) headlineIdentities else bodyIdentities
                    if (target in baseIdentities) {
                        put(roleName, preset)
                    }
                }
            }
        }

        private fun resolveAlias(name: String): String {
            var current = name
            val visited = HashSet<String>(4)
            while (visited.add(current)) {
                current = aliases[current] ?: break
            }
            return current
        }

        private fun primaryFontsOf(familyName: String): Set<FontFileIdentity> =
            primaryFontsByFamily[resolveAlias(familyName)].orEmpty()

        private fun firstFontOf(familyName: String): FontFileIdentity? =
            firstFontByFamily[resolveAlias(familyName)]

        companion object {
            fun load(): SystemFontIndex {
                val systemFontMap = Typeface.getSystemFontMap().orEmpty()
                val primaryFontsByFamily = HashMap<String, Set<FontFileIdentity>>()
                val firstFontByFamily = HashMap<String, FontFileIdentity>()
                val aliases = HashMap<String, String>()
                try {
                    val config = SystemFonts.getSystemPreinstalledFontConfig()
                    for (namedList in config.namedFamilyLists) {
                        val primaryFamily = namedList.families.firstOrNull() ?: continue
                        val fonts = primaryFamily.fontList
                        if (fonts.isEmpty()) continue
                        val identities = HashSet<FontFileIdentity>(fonts.size)
                        for (font in fonts) {
                            val identity = FontFileIdentity(font.file.absolutePath, font.ttcIndex)
                            identities.add(identity)
                        }
                        primaryFontsByFamily[namedList.name] = identities
                        val first = fonts[0]
                        firstFontByFamily[namedList.name] =
                            FontFileIdentity(first.file.absolutePath, first.ttcIndex)
                    }
                    for (alias in config.aliases) {
                        aliases[alias.name] = alias.original
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to read preinstalled font config", e)
                }
                return SystemFontIndex(
                    systemFontMap = systemFontMap,
                    primaryFontsByFamily = primaryFontsByFamily,
                    firstFontByFamily = firstFontByFamily,
                    aliases = aliases,
                )
            }
        }
    }

    companion object {
        private const val TAG = "FontRepository"
        private const val DEFAULT_FONT_FAMILY = "sans-serif"
        private const val CONFIG_HEADLINE_FONT_FEATURE_SETTINGS =
            "config_headlineFontFeatureSettings"

        const val DEFAULT_KEY = ""

        const val ROLE_DISPLAY_LARGE_EMPHASIZED = "variable-display-large-emphasized"
        const val ROLE_HEADLINE_MEDIUM = "variable-headline-medium"
        const val ROLE_TITLE_MEDIUM = "variable-title-medium"
        const val ROLE_TITLE_MEDIUM_EMPHASIZED = "variable-title-medium-emphasized"
        const val ROLE_BODY_LARGE = "variable-body-large"
        const val ROLE_BODY_MEDIUM = "variable-body-medium"
        const val ROLE_LABEL_MEDIUM = "variable-label-medium"

        // Pairs of (variable role family name, usesHeadlineFont) matching Typeface.updateDefaultFont.
        private val VARIABLE_ROLES =
            listOf(
                ROLE_DISPLAY_LARGE_EMPHASIZED to true,
                ROLE_HEADLINE_MEDIUM to true,
                ROLE_TITLE_MEDIUM to false,
                ROLE_TITLE_MEDIUM_EMPHASIZED to false,
                ROLE_BODY_LARGE to false,
                ROLE_BODY_MEDIUM to false,
                ROLE_LABEL_MEDIUM to false,
            )
    }
}
