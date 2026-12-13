package com.senzaproject.createapp.di

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.senzaproject.createapp.ui.apk.ApkManagerViewModel
import com.senzaproject.createapp.ui.builder.BuildViewModel
import com.senzaproject.createapp.ui.github.CloudBuildViewModel
import com.senzaproject.createapp.ui.github.GitHubViewModel
import com.senzaproject.createapp.ui.keystore.KeystoreManagerViewModel
import com.senzaproject.createapp.ui.editor.EditorViewModel
import com.senzaproject.createapp.ui.explorer.ExplorerViewModel
import com.senzaproject.createapp.ui.home.HomeViewModel
import com.senzaproject.createapp.ui.projects.ProjectsViewModel
import com.senzaproject.createapp.ui.settings.SettingsViewModel
import com.senzaproject.createapp.ui.terminal.TerminalViewModel

/** Pabrik ViewModel tunggal yang menyuntikkan dependensi dari [AppContainer]. */
class AppViewModelFactory(
    private val container: AppContainer,
) : ViewModelProvider.Factory {

    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = when {
        modelClass.isAssignableFrom(HomeViewModel::class.java) -> HomeViewModel(
            observeProjects = container.observeProjects,
            crashReporter = container.crashReporter,
            dispatchers = container.dispatchers,
        ) as T

        modelClass.isAssignableFrom(ProjectsViewModel::class.java) -> ProjectsViewModel(
            observeProjects = container.observeProjects,
            repository = container.projectRepository,
            transfer = container.projectTransfer,
        ) as T

        modelClass.isAssignableFrom(ExplorerViewModel::class.java) -> ExplorerViewModel(
            projects = container.projectRepository,
            files = container.projectFiles,
        ) as T

        modelClass.isAssignableFrom(SettingsViewModel::class.java) -> SettingsViewModel(
            getAppDiagnostics = container.getAppDiagnostics,
            logger = container.logger,
        ) as T

        modelClass.isAssignableFrom(EditorViewModel::class.java) -> EditorViewModel(
            files = container.projectFiles,
        ) as T

        modelClass.isAssignableFrom(TerminalViewModel::class.java) -> TerminalViewModel(
            session = container.terminalSession,
            termux = container.termuxEnvironment,
            observeProjects = container.observeProjects,
            projectDirectory = container::projectDirectoryPath,
        ) as T

        modelClass.isAssignableFrom(BuildViewModel::class.java) -> BuildViewModel(
            session = container.buildSession,
            history = container.buildHistory,
            settings = container.buildSettings,
            observeProjects = container.observeProjects,
            termux = container.termuxEnvironment,
            files = container.projectFiles,
            countKeystores = { container.keystoreVault.list().size },
        ) as T

        modelClass.isAssignableFrom(ApkManagerViewModel::class.java) -> ApkManagerViewModel(
            manager = container.artifactManager,
            stager = container.apkStager,
            settings = container.buildSettings,
            observeProjects = container.observeProjects,
            readInfo = container.readApkInfo,
            signer = container.apkSignCoordinator,
            vault = container.keystoreVault,
        ) as T

        modelClass.isAssignableFrom(KeystoreManagerViewModel::class.java) -> KeystoreManagerViewModel(
            vault = container.keystoreVault,
            readBytes = container.readUriBytes,
            writeBytes = container.writeUriBytes,
        ) as T

        modelClass.isAssignableFrom(GitHubViewModel::class.java) -> GitHubViewModel(
            tokens = container.gitTokenVault,
            api = container.gitHubApi,
            ops = container.gitOps,
            registrar = container.clonedProjectRegistrar,
            observeProjects = container.observeProjects,
            projectDir = { id -> java.io.File(container.projectDirectoryPath(id)) },
        ) as T

        modelClass.isAssignableFrom(CloudBuildViewModel::class.java) -> CloudBuildViewModel(
            tokens = container.gitTokenVault,
            runner = container.cloudBuildRunner,
            ops = container.gitOps,
            store = container.artifactStore,
            settings = container.buildSettings,
            projectDir = { id -> java.io.File(container.projectDirectoryPath(id)) },
            workRoot = container.cloudWorkRoot,
        ) as T

        else -> throw IllegalArgumentException("ViewModel tidak dikenal: ${modelClass.name}")
    }
}
