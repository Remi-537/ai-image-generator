package com.kk.aiimagegeneratorbackend.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.kk.aiimagegeneratorbackend.model.Chat.Attachment;
import com.kk.aiimagegeneratorbackend.model.Chat.Conversation;
import com.kk.aiimagegeneratorbackend.model.Chat.Message;
import com.kk.aiimagegeneratorbackend.model.Chat.Reply;
import com.kk.aiimagegeneratorbackend.model.Chat.Status;

@Mapper
public interface ChatMapper {

    String CONVERSATION = """
            c.id, c.employee_id AS employeeId, c.title, c.created_at AS createdAt, c.updated_at AS updatedAt,
            (SELECT r.status FROM chat_replies r WHERE r.conversation_id = c.id
                ORDER BY r.created_at DESC, r.id DESC LIMIT 1) AS latestStatus
            """;

    String MESSAGE = """
            id, conversation_id AS conversationId, employee_id AS employeeId, sequence_no AS sequence,
            text_content AS text, active_reply_id AS activeReplyId, created_at AS createdAt
            """;

    String REPLY = """
            id, message_id AS messageId, conversation_id AS conversationId, employee_id AS employeeId,
            version_no AS version, client_request_id AS clientRequestId, thinking, search_enabled AS search,
            status, answer, provider_blocks AS providerBlocks, error_code AS errorCode, revision,
            created_at AS createdAt, updated_at AS updatedAt
            """;

    String ATTACHMENT = """
            a.id, a.employee_id AS employeeId, a.original_name AS filename, a.media_type AS mediaType,
            a.byte_size AS size, a.thumbnail, a.provider_file_id AS providerFileId,
            a.provider_expires_at AS providerExpiresAt, a.created_at AS createdAt
            """;

    @Select("SELECT id FROM employees WHERE id = #{employeeId} AND active = TRUE FOR UPDATE")
    String lockEmployee(String employeeId);

    @Insert("""
            INSERT INTO chat_conversations (id, employee_id, title, created_at, updated_at)
            VALUES (#{id}, #{employeeId}, #{title}, #{createdAt}, #{updatedAt})
            """)
    void insertConversation(Conversation conversation);

    @Select("SELECT " + CONVERSATION + " FROM chat_conversations c WHERE c.employee_id = #{employeeId} AND c.id = #{id}")
    Conversation conversation(String employeeId, String id);

    @Select("""
            <script>
            SELECT
            """ + CONVERSATION + """
            FROM chat_conversations c WHERE c.employee_id = #{employeeId}
            <if test="beforeId != null">
                AND (c.updated_at &lt; #{beforeAt} OR (c.updated_at = #{beforeAt} AND c.id &lt; #{beforeId}))
            </if>
            ORDER BY c.updated_at DESC, c.id DESC LIMIT #{limit}
            </script>
            """)
    List<Conversation> conversations(String employeeId, Long beforeAt, String beforeId, int limit);

    @Update("""
            UPDATE chat_conversations SET title = #{title}, updated_at = #{now}
            WHERE employee_id = #{employeeId} AND id = #{id}
            """)
    int rename(String employeeId, String id, String title, long now);

    @Update("""
            UPDATE chat_conversations SET updated_at = #{now} WHERE employee_id = #{employeeId} AND id = #{id}
            """)
    void touch(String employeeId, String id, long now);

    @Delete("DELETE FROM chat_conversations WHERE employee_id = #{employeeId} AND id = #{id}")
    int deleteConversation(String employeeId, String id);

    @Select("SELECT COALESCE(MAX(sequence_no), 0) FROM chat_messages WHERE conversation_id = #{conversationId}")
    long lastSequence(String conversationId);

    @Insert("""
            INSERT INTO chat_messages (id, conversation_id, employee_id, sequence_no, text_content, active_reply_id, created_at)
            VALUES (#{id}, #{conversationId}, #{employeeId}, #{sequence}, #{text}, #{activeReplyId}, #{createdAt})
            """)
    void insertMessage(Message message);

    @Update("UPDATE chat_messages SET active_reply_id = #{replyId} WHERE employee_id = #{employeeId} AND id = #{id}")
    void selectReply(String employeeId, String id, String replyId);

    @Update("UPDATE chat_replies SET answer = #{answer}, provider_blocks = #{details} WHERE id = #{id}")
    void seedReply(String id, String answer, String details);

    @Select("SELECT " + MESSAGE + " FROM chat_messages WHERE employee_id = #{employeeId} AND id = #{id}")
    Message message(String employeeId, String id);

    @Select("""
            <script>
            SELECT
            """ + MESSAGE + """
            FROM chat_messages WHERE employee_id = #{employeeId} AND conversation_id = #{conversationId}
            AND NOT EXISTS (SELECT 1 FROM chat_image_revisions WHERE revision_message_id = chat_messages.id)
            <if test="before != null">AND sequence_no &lt; #{before}</if>
            ORDER BY sequence_no DESC LIMIT #{limit}
            </script>
            """)
    List<Message> messages(String employeeId, String conversationId, Long before, int limit);

    @Select("SELECT " + REPLY + " FROM chat_replies WHERE employee_id = #{employeeId} AND id = #{id}")
    Reply reply(String employeeId, String id);

    @Select("SELECT " + REPLY + " FROM chat_replies WHERE employee_id = #{employeeId} AND client_request_id = #{requestId}")
    Reply submitted(String employeeId, String requestId);

    @Select("SELECT " + REPLY + " FROM chat_replies WHERE employee_id = #{employeeId} AND message_id = #{messageId} ORDER BY version_no")
    List<Reply> replies(String employeeId, String messageId);

    @Select("SELECT COUNT(*) FROM chat_replies WHERE conversation_id = #{conversationId} AND status IN ('QUEUED', 'RUNNING')")
    int activeReplies(String conversationId);

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM chat_replies WHERE message_id = #{messageId}")
    int lastVersion(String messageId);

    @Insert("""
            INSERT INTO chat_replies (id, message_id, conversation_id, employee_id, version_no, client_request_id,
                thinking, search_enabled, status, answer, revision, created_at, updated_at)
            VALUES (#{id}, #{messageId}, #{conversationId}, #{employeeId}, #{version}, #{clientRequestId},
                #{thinking}, #{search}, #{status}, #{answer}, #{revision}, #{createdAt}, #{updatedAt})
            """)
    void insertReply(Reply reply);

    @Select("SELECT " + REPLY + """
            FROM chat_replies WHERE status = 'QUEUED' ORDER BY created_at, id LIMIT #{limit}
            """)
    List<Reply> queued(int limit);

    @Update("""
            UPDATE chat_replies SET status = 'RUNNING', revision = revision + 1, updated_at = #{now}
            WHERE id = #{id} AND status = 'QUEUED'
            """)
    int claim(String id, long now);

    @Update("""
            UPDATE chat_replies
            SET status = #{status}, answer = #{answer}, provider_blocks = #{providerBlocks}, error_code = #{errorCode},
                revision = revision + 1, updated_at = #{now}
            WHERE id = #{id} AND status = 'RUNNING'
            """)
    int saveReply(String id, Status status, String answer, String providerBlocks, String errorCode, long now);

    @Update("""
            UPDATE chat_replies SET status = 'STOPPED', revision = revision + 1, updated_at = #{now}
            WHERE employee_id = #{employeeId} AND id = #{id} AND status IN ('QUEUED', 'RUNNING')
            """)
    int stop(String employeeId, String id, long now);

    @Update("""
            UPDATE chat_replies SET status = 'INTERRUPTED', error_code = 'REPLY_INTERRUPTED',
                revision = revision + 1, updated_at = #{now}
            WHERE status = 'RUNNING' AND updated_at < #{before}
            """)
    int recover(long before, long now);

    @Insert("""
            INSERT INTO chat_attachments (id, employee_id, original_name, media_type, byte_size, thumbnail,
                provider_file_id, provider_expires_at, created_at)
            VALUES (#{id}, #{employeeId}, #{filename}, #{mediaType}, #{size}, #{thumbnail},
                #{providerFileId}, #{providerExpiresAt}, #{createdAt})
            """)
    void insertAttachment(Attachment attachment);

    @Select("SELECT " + ATTACHMENT + " FROM chat_attachments a WHERE a.employee_id = #{employeeId} AND a.id = #{id}")
    Attachment attachment(String employeeId, String id);

    @Update("""
            UPDATE chat_attachments SET provider_file_id = #{providerFileId}, provider_expires_at = #{expiresAt}
            WHERE employee_id = #{employeeId} AND id = #{id}
            """)
    int updateProviderFile(String employeeId, String id, String providerFileId, Long expiresAt);

    @Insert("""
            INSERT INTO chat_message_attachments (message_id, attachment_id, position_no)
            VALUES (#{messageId}, #{attachmentId}, #{position})
            """)
    void linkAttachment(String messageId, String attachmentId, int position);

    @Select("SELECT " + ATTACHMENT + """
            FROM chat_attachments a JOIN chat_message_attachments l ON l.attachment_id = a.id
            WHERE a.employee_id = #{employeeId} AND l.message_id = #{messageId}
            ORDER BY l.position_no
            """)
    List<Attachment> attachments(String employeeId, String messageId);

    @Select("SELECT DISTINCT " + ATTACHMENT + """
            FROM chat_attachments a JOIN chat_message_attachments l ON l.attachment_id = a.id
            JOIN chat_messages m ON m.id = l.message_id
            WHERE a.employee_id = #{employeeId} AND m.conversation_id = #{conversationId}
            """)
    List<Attachment> conversationAttachments(String employeeId, String conversationId);

    @Select("SELECT " + ATTACHMENT + """
            FROM chat_attachments a WHERE a.created_at < #{before}
            AND NOT EXISTS (SELECT 1 FROM chat_message_attachments l WHERE l.attachment_id = a.id)
            ORDER BY a.created_at LIMIT 50
            """)
    List<Attachment> expiredAttachments(long before);

    @Delete("""
            DELETE FROM chat_attachments WHERE employee_id = #{employeeId} AND id = #{id}
            AND NOT EXISTS (SELECT 1 FROM chat_message_attachments l WHERE l.attachment_id = #{id})
            """)
    int deleteUnusedAttachment(String employeeId, String id);
}
