package com.hyperdm.storage.preferences

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore

/**
 * The single DataStore for the app's preferences.
 *
 * DataStore refuses two active instances over the same file, and the transfer and AI ranking
 * stores share `hyperdm_prefs`, so the delegate must be declared exactly once.
 */
internal val Context.dataStore by preferencesDataStore(name = "hyperdm_prefs")
