package eu.kanade.tachiyomi.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Home
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.Settings
import mihon.icons.materialsymbols.roundedfilled.Home
import tachiyomi.domain.source.model.Source as DomainSource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.LocalSource

data object HomeTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val icon = if (isSelected) {
                rememberVectorPainter(MaterialSymbols.RoundedFilled.Home)
            } else {
                rememberVectorPainter(MaterialSymbols.Rounded.Home)
            }
            return TabOptions(
                index = 2u,
                title = stringResource(MR.strings.label_home),
                icon = icon,
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val sourcePreferences = remember { context.appGraph.sourcePreferences }
        val sourceManager = remember { context.appGraph.sourceManager }

        val homeSourceId by sourcePreferences.homeSourceId.changes()
            .collectAsStateWithLifecycle(initialValue = sourcePreferences.homeSourceId.get())
        val allSources by sourceManager.sources.collectAsStateWithLifecycle(initialValue = null)

        var showSourcePicker by rememberSaveable { mutableStateOf(false) }

        val catalogueSources = remember(allSources) {
            val list = allSources.orEmpty().filterIsInstance<CatalogueSource>()
            val online = list.filter { it.id != LocalSource.ID }
            (online.ifEmpty { list })
                .sortedBy { it.name.lowercase() }
                .map {
                    DomainSource(
                        id = it.id,
                        lang = it.lang,
                        name = it.name,
                        supportsLatest = it.supportsLatest,
                        isStub = false,
                    )
                }
        }
        val activeSource = remember(catalogueSources, homeSourceId) {
            catalogueSources.firstOrNull { it.id == homeSourceId }
        }

        val selectHomeSource: (DomainSource) -> Unit = { source ->
            sourcePreferences.homeSourceId.set(source.id)
            sourcePreferences.homeSourceName.set(source.name)
            showSourcePicker = false
        }

        when {
            allSources == null -> LoadingScreen()
            activeSource != null -> {
                key(activeSource.id) {
                    val browseScreen = remember(activeSource.id) {
                        BrowseSourceScreen(
                            sourceId = activeSource.id,
                            isHomeTab = true,
                            onChangeHomeSource = { showSourcePicker = true },
                        )
                    }
                    browseScreen.Content()
                }
            }
            else -> {
                SelectFavoriteExtensionHome(
                    sources = catalogueSources,
                    onSelectSource = selectHomeSource,
                    onSearchClick = { navigator.push(GlobalSearchScreen("")) },
                    onSettingsClick = { navigator.push(SettingsScreen()) },
                    onExploreExtensionsClick = {
                        scope.launch { HomeScreen.openTab(HomeScreen.Tab.Browse(toExtensions = true)) }
                    },
                )
            }
        }

        if (showSourcePicker && catalogueSources.isNotEmpty()) {
            FavoriteExtensionPickerDialog(
                sources = catalogueSources,
                selectedSourceId = homeSourceId,
                onSelectSource = selectHomeSource,
                onDismissRequest = { showSourcePicker = false },
            )
        }
    }
}

@Composable
private fun SelectFavoriteExtensionHome(
    sources: List<DomainSource>,
    onSelectSource: (DomainSource) -> Unit,
    onSearchClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onExploreExtensionsClick: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "Luxi",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                },
                actions = {
                    IconButton(onClick = onSearchClick) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Search,
                            contentDescription = "Search",
                        )
                    }
                    IconButton(onClick = onSettingsClick) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Settings,
                            contentDescription = "Settings",
                        )
                    }
                },
            )
        },
    ) { paddingValues ->
        if (sources.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(MaterialTheme.padding.large),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "No extensions installed",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "Install an extension to pin it to your Home tab.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MaterialTheme.padding.small, bottom = MaterialTheme.padding.medium),
                )
                Button(onClick = onExploreExtensionsClick) {
                    Text(text = stringResource(MR.strings.label_extensions))
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues),
                contentPadding = PaddingValues(vertical = MaterialTheme.padding.small),
            ) {
                item(key = "header") {
                    Column(
                        modifier = Modifier.padding(
                            horizontal = MaterialTheme.padding.medium,
                            vertical = MaterialTheme.padding.small,
                        ),
                    ) {
                        Text(
                            text = "Choose Your Home Extension",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Select your favorite extension to show directly on Home. You can change it anytime from the top bar.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = MaterialTheme.padding.extraSmall),
                        )
                    }
                }
                items(
                    items = sources,
                    key = { it.id },
                ) { source ->
                    BaseSourceItem(
                        source = source,
                        onClickItem = { onSelectSource(source) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FavoriteExtensionPickerDialog(
    sources: List<DomainSource>,
    selectedSourceId: Long,
    onSelectSource: (DomainSource) -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = "Select Favorite Extension") },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp),
            ) {
                items(
                    items = sources,
                    key = { it.id },
                ) { source ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectSource(source) }
                            .padding(vertical = MaterialTheme.padding.extraSmall),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = source.id == selectedSourceId,
                            onClick = null,
                        )
                        Text(
                            text = source.visualName,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = MaterialTheme.padding.small),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}
