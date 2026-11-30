package iecxiv.yewdroid

/** Columns to show in result rows, from the native COLUMNS setting; null while the settings are not loaded. */
fun resultColumns(options: List<ConfigOption>?): Set<String>? =
    options?.firstOrNull { it.key == "COLUMNS" }?.value
        ?.split(' ')
        ?.map { it.substringBefore(':').trim().lowercase() }
        ?.filter { it.isNotEmpty() }
        ?.toSet()
