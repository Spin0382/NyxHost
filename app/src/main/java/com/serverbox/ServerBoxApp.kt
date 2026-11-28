package com.serverbox

import android.app.Application
import android.content.Context
import com.serverbox.data.ConsoleStore
import com.serverbox.data.ServerRepository
import com.serverbox.engine.ProcessHost
import com.serverbox.runtime.RuntimeInstaller
import com.serverbox.runtime.TerrariaInstaller
import com.serverbox.tunnel.PlayitManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Application-scoped singletons. No DI framework: keeps startup instant and the APK small. */
class ServerBoxApp : Application() {

    lateinit var repository: ServerRepository
        private set
    lateinit var console: ConsoleStore
        private set
    lateinit var processHost: ProcessHost
        private set
    lateinit var runtimeInstaller: RuntimeInstaller
        private set
    lateinit var terrariaInstaller: TerrariaInstaller
        private set
    lateinit var playit: PlayitManager
        private set

    override fun onCreate() {
        super.onCreate()
        repository = ServerRepository(File(filesDir, "servers"))
        console = ConsoleStore()
        processHost = ProcessHost(
            console,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            File(filesDir, "run"),
        )
        runtimeInstaller = RuntimeInstaller(File(filesDir, "prefix"), File(filesDir, "cache"))
        terrariaInstaller = TerrariaInstaller(File(filesDir, "cache"))
        playit = PlayitManager(File(filesDir, "playit"), console)

        // El indice se lee en IO durante el arranque en lugar de en el primer frame.
        startupScope.launch(Dispatchers.IO) { repository.preload() }
    }

    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        fun from(context: Context): ServerBoxApp =
            context.applicationContext as ServerBoxApp
    }
}
