package com.kk.aiimagegeneratorbackend.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.kk.aiimagegeneratorbackend.model.ChatImage.Stored;

@Mapper
public interface ChatImageMapper {

    String FIELDS = """
            message_id AS messageId, job_id AS jobId, employee_id AS employeeId, conversation_id AS conversationId,
            client_request_id AS clientRequestId, request_json AS requestJson, asset_ids AS assetIds,
            rewritten_prompt AS rewrittenPrompt
            """;

    @Insert("""
            INSERT INTO chat_image_turns
                (message_id, job_id, employee_id, conversation_id, client_request_id, request_json, asset_ids)
            VALUES (#{messageId}, #{jobId}, #{employeeId}, #{conversationId}, #{clientRequestId}, #{requestJson}, #{assetIds})
            """)
    void insert(Stored turn);

    @Select("SELECT " + FIELDS + " FROM chat_image_turns WHERE employee_id = #{employeeId} AND job_id = #{jobId}")
    Stored job(String employeeId, String jobId);

    @Select("""
            SELECT
            """ + FIELDS + """
            FROM chat_image_turns t LEFT JOIN chat_image_revisions r ON r.revision_message_id = t.message_id
            WHERE t.employee_id = #{employeeId} AND (t.message_id = #{messageId} OR r.root_message_id = #{messageId})
            ORDER BY (SELECT m.sequence_no FROM chat_messages m WHERE m.id = t.message_id) DESC
            """)
    List<Stored> versions(String employeeId, String messageId);

    @Select("SELECT root_message_id FROM chat_image_revisions WHERE revision_message_id = #{messageId}")
    String rootMessage(String messageId);

    @Insert("""
            INSERT INTO chat_image_revisions (revision_message_id, root_message_id)
            VALUES (#{messageId}, #{rootMessageId})
            """)
    void insertRevision(String messageId, String rootMessageId);

    @Select("""
            SELECT
            """ + FIELDS + """
            FROM chat_image_turns WHERE employee_id = #{employeeId} AND client_request_id = #{clientRequestId}
            """)
    Stored submitted(String employeeId, String clientRequestId);

    @Select("""
            SELECT t.job_id FROM chat_image_turns t
            JOIN chat_messages m ON m.id = t.message_id
            JOIN image_jobs j ON j.id = t.job_id
            WHERE t.employee_id = #{employeeId} AND t.conversation_id = #{conversationId} AND j.status = 'COMPLETED'
            ORDER BY m.sequence_no DESC LIMIT 1
            """)
    String latest(String employeeId, String conversationId);

    @Select("""
            SELECT COUNT(*) FROM chat_image_turns t JOIN image_jobs j ON j.id = t.job_id
            WHERE t.employee_id = #{employeeId} AND t.conversation_id = #{conversationId}
            AND j.status IN ('QUEUED', 'SUBMITTING', 'SAVING')
            """)
    int active(String employeeId, String conversationId);

    @Update("UPDATE chat_image_turns SET rewritten_prompt = #{prompt} WHERE job_id = #{jobId}")
    int rewrite(String jobId, String prompt);

    @Select("SELECT mode FROM chat_composer_modes WHERE conversation_id = #{conversationId}")
    String mode(String conversationId);

    @Insert("""
            INSERT INTO chat_composer_modes (conversation_id, mode) VALUES (#{conversationId}, #{mode})
            ON DUPLICATE KEY UPDATE mode = #{mode}
            """)
    void saveMode(String conversationId, String mode);
}
