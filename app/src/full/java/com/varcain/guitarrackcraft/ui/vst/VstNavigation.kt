/*
 * Copyright (C) 2026 Kamil Lulko <kamil.lulko@gmail.com>
 * Licensed under GPL v3 — see app/src/main/cpp/plugin/IPlugin.h for full notice.
 */

package com.varcain.guitarrackcraft.ui.vst

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument

const val VST_MANAGER_ROUTE = "vst_manager"

// Picker the manager opens on arrival (plugin browser shortcuts)
const val VST_ACTION_IMPORT = "import"
const val VST_ACTION_INSTALL = "install"

private const val VST_ACTION_ARG = "action"

fun vstManagerActionRoute(action: String) = "$VST_MANAGER_ROUTE?$VST_ACTION_ARG=$action"

fun NavGraphBuilder.vstManagerRoute(navController: NavController) {
    composable(
        route = "$VST_MANAGER_ROUTE?$VST_ACTION_ARG={$VST_ACTION_ARG}",
        arguments = listOf(navArgument(VST_ACTION_ARG) {
            type = NavType.StringType
            nullable = true
            defaultValue = null
        })
    ) { entry ->
        VstManagerScreen(
            onNavigateBack = { navController.popBackStack() },
            initialAction = entry.arguments?.getString(VST_ACTION_ARG)
        )
    }
}
