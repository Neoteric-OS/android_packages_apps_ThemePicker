/*
 * SPDX-FileCopyrightText: Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.customization.picker.font.ui.viewmodel

import com.android.customization.picker.font.data.repository.FontOptionModel
import com.android.customization.picker.font.data.repository.FontRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.scopes.ViewModelScoped
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn

class FontPickerViewModel
@AssistedInject
constructor(
    private val repository: FontRepository,
    @Assisted private val viewModelScope: CoroutineScope,
) {
    private val fontOptions =
        repository.fontOptions.shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)

    val isFontCustomizationAvailable: Flow<Boolean> = fontOptions.map { it.size > 1 }

    /** The currently applied font, falling back to the default when its overlay is gone. */
    val selectedFontOption: Flow<FontOptionModel> =
        combine(fontOptions, repository.selectedFontKey) { options, key ->
            options.firstOrNull { it.key == key } ?: options.first()
        }

    @ViewModelScoped
    @AssistedFactory
    interface Factory {
        fun create(viewModelScope: CoroutineScope): FontPickerViewModel
    }
}
