package org.siloserver.silo.util

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

actual val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
// kotlinx-coroutines-swing provides Dispatchers.Main on the AWT event thread.
actual val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
