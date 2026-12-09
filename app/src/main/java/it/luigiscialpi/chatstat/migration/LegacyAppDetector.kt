package it.luigiscialpi.chatstat.migration

import android.content.pm.PackageManager
import android.os.Build

/** Pacchetti della vecchia app WhatStat: release e debug. */
internal val LEGACY_PACKAGE_NAMES = listOf("com.whatstats", "com.whatstats.debug")

/** Vero se almeno uno dei pacchetti della vecchia app risulta installato. Logica pura, testabile. */
internal fun isLegacyAppInstalled(isInstalled: (String) -> Boolean): Boolean = LEGACY_PACKAGE_NAMES.any(isInstalled)

/**
 * Decide se mostrare la nota di migrazione.
 * Debug: sempre (serve per provare la pagina). Release: solo al primo avvio e solo con la vecchia app installata.
 */
internal fun shouldShowMigrationNote(
    isDebugBuild: Boolean,
    isFirstView: Boolean,
    legacyAppInstalled: Boolean,
): Boolean = isDebugBuild || (isFirstView && legacyAppInstalled)

/** Controlla con PackageManager. Funziona perché i pacchetti sono nel blocco <queries> del manifest. */
@Suppress("DEPRECATION")
internal fun PackageManager.isPackageInstalled(packageName: String): Boolean =
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            getPackageInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
