package dev.ocapp.core.data

import dev.ocapp.core.model.Chat
import dev.ocapp.core.model.Message
import kotlinx.coroutines.flow.Flow

/** A repository the UI can watch. */
interface ObservableChatRepository : ChatRepository {
    fun observeChats(): Flow<List<Chat>>
    fun observeChat(id: String): Flow<Chat?>
    fun observeMessages(chatId: String): Flow<List<Message>>

    /** Called at startup: runs that were streaming when the process died become interrupted. */
    suspend fun markStreamingInterrupted()
}
