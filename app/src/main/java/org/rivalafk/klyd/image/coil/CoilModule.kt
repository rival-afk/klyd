/*
 * Copyright (c) 2023 Klyd Project
 * CoilModule.kt is part of Klyd.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
 
package org.rivalafk.klyd.image.coil

import android.content.ComponentCallbacks2
import android.content.Context
import coil3.ImageLoader
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.transitionFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
class CoilModule {
    @Singleton
    @Provides
    fun imageLoader(
        @ApplicationContext context: Context,
        coverKeyer: CoverFetcher.Keyer,
        coverFactory: CoverFetcher.Factory,
        galleryKeyer: GalleryComposeFetcher.Keyer,
        galleryFetcherFactory: GalleryComposeFetcher.Factory,
        smatteringKeyer: SmatteringCompositionFetcher.Keyer,
        smatteringFetcherFactory: SmatteringCompositionFetcher.Factory,
        stackKeyer: StackCompositionFetcher.Keyer,
        stackFetcherFactory: StackCompositionFetcher.Factory,
    ) =
        ImageLoader.Builder(context)
            // Covers are monochrome and decoded small (RGB_565); a hard cap keeps the app
            // well below the old ~25% of heap default instead of growing with the library.
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizeBytes(8L * 1024 * 1024)
                    .build()
            }
            .components {
                add(coverKeyer)
                add(coverFactory)
                add(galleryKeyer)
                add(galleryFetcherFactory)
                add(smatteringKeyer)
                add(smatteringFetcherFactory)
                add(stackKeyer)
                add(stackFetcherFactory)
            }
            // Use our own crossfade with error drawable support
            .transitionFactory(ErrorCrossfadeTransitionFactory())
            // Not downloading anything, so no disk-caching
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
            .also { loader ->
                context.registerComponentCallbacks(
                    object : ComponentCallbacks2 {
                        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
                        override fun onLowMemory() = Unit
                        override fun onTrimMemory(level: Int) {
                            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                                loader.memoryCache?.clear()
                            }
                        }
                    },
                )
            }
}
