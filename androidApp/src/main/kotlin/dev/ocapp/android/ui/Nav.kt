package dev.ocapp.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dev.ocapp.android.AppContainer
import dev.ocapp.android.ui.chat.ChatScreen
import dev.ocapp.android.ui.chats.ChatListScreen
import dev.ocapp.android.ui.settings.SettingsScreen
import dev.ocapp.android.ui.settings.MemoryRoute
import dev.ocapp.android.ui.theme.Oc
import kotlinx.coroutines.launch

/**
 * Home is a new chat. Chats, search and settings live in a drawer: the top-left button opens it,
 * and so does a swipe from the left edge.
 */
@Composable
fun OcappNav(container: AppContainer) {
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val openDrawer: () -> Unit = { scope.launch { drawer.open() } }
    fun fromDrawer(action: () -> Unit) { action(); scope.launch { drawer.close() } }
    // Never pop the start screen: an empty back stack leaves a blank window.
    val back: () -> Unit = { if (nav.previousBackStackEntry != null) nav.popBackStack() }
    // A chat opened from the drawer replaces the one on screen; back returns to the new-chat home.
    val openChat: (String) -> Unit = { id -> nav.navigate("chat/$id") { popUpTo("new"); launchSingleTop = true } }
    // A search result: the chat, with find-in-chat already on the searched text.
    val openFound: (String, String) -> Unit = { id, q ->
        nav.navigate("chat/$id?find=${android.net.Uri.encode(q)}") { popUpTo("new"); launchSingleTop = true }
    }
    val newChat: () -> Unit = { nav.navigate("new") { popUpTo("new") { inclusive = true } } }

    BackHandler(enabled = drawer.isOpen) { scope.launch { drawer.close() } }

    // "Answer ready" notification → that chat.
    val requested by container.openChatRequest.collectAsState()
    LaunchedEffect(requested) {
        requested?.let { id -> container.openChatRequest.value = null; drawer.close(); openChat(id) }
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = true,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = Oc.colors.paper,
                drawerShape = RoundedCornerShape(6.dp),
                windowInsets = WindowInsets(0),
                modifier = Modifier.fillMaxWidth(0.86f),
            ) {
                ChatListScreen(
                    container,
                    openChat = { id -> fromDrawer { openChat(id) } },
                    openFound = { id, q -> fromDrawer { openFound(id, q) } },
                    openSettings = { fromDrawer { nav.navigate("settings") { launchSingleTop = true } } },
                    newChat = { fromDrawer(newChat) },
                    openTasks = { fromDrawer { nav.navigate("tasks") { launchSingleTop = true } } },
                    openDeleted = { fromDrawer { nav.navigate("deleted") { launchSingleTop = true } } },
                )
            }
        },
    ) {
        // No transition animations: screens switch instantly.
        NavHost(
            nav, startDestination = "new",
            enterTransition = { EnterTransition.None }, exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None }, popExitTransition = { ExitTransition.None },
        ) {
            // A new chat stays a draft until its first message, so leaving it leaves nothing behind.
            composable("new") {
                val draft = remember { dev.ocapp.core.model.Chat(modelId = container.settings.state.value.defaultModel) }
                ChatScreen(
                    container, chatId = draft.id, draft = draft, back = openDrawer,
                    openChat = openChat, openSettings = { nav.navigate("settings") },
                )
            }
            composable(
                "chat/{id}?find={find}",
                arguments = listOf(
                    navArgument("id") { type = NavType.StringType },
                    navArgument("find") { type = NavType.StringType; nullable = true; defaultValue = null },
                ),
            ) { entry ->
                ChatScreen(
                    container, chatId = entry.arguments!!.getString("id")!!, back = openDrawer,
                    openChat = openChat, openSettings = { nav.navigate("settings") },
                    initialSearch = entry.arguments?.getString("find")?.takeIf { it.isNotBlank() },
                )
            }
            composable("settings") {
                SettingsScreen(container, back = back, openMemory = { id -> nav.navigate("memory/$id") }, openChat = openChat)
            }
            composable("tasks") {
                val tasks by container.repo.observeTasks().collectAsState(initial = emptyList())
                dev.ocapp.android.ui.memory.TasksScreen(tasks,
                    onUpdate = { m -> scope.launch { container.repo.upsertMemory(m) } },
                    onOpenChat = openChat, onBack = back)
            }
            composable("deleted") {
                // Reloaded after each restore (and when coming back to this screen).
                var version by remember { androidx.compose.runtime.mutableIntStateOf(0) }
                val chats by androidx.compose.runtime.produceState(emptyList<dev.ocapp.core.model.Chat>(), version) { value = container.repo.deletedChats() }
                val memories by androidx.compose.runtime.produceState(emptyList<dev.ocapp.core.memory.Memory>(), version) { value = container.repo.deletedMemories() }
                dev.ocapp.android.ui.memory.DeletedScreen(chats, memories,
                    onOpenChat = openChat, onOpenMemory = { id -> nav.navigate("memory/$id") },
                    onRestoreChat = { chat -> scope.launch {
                        container.repo.upsertChat(chat.copy(deletedAt = null, updatedAt = dev.ocapp.core.model.nowMillis())); version++
                    } },
                    onRestoreMemory = { m -> scope.launch { dev.ocapp.core.tasks.Tasks.restore(container.repo, m); version++ } },
                    onBack = back)
            }
            composable("memory/{id}", arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                MemoryRoute(container, entry.arguments!!.getString("id")!!, back = back)
            }
        }
    }
}
