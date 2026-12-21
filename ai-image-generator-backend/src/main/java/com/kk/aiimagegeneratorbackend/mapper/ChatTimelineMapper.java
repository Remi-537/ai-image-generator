package com.kk.aiimagegeneratorbackend.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface ChatTimelineMapper {

    record Link(String messageId, String conversationId, String parentMessageId, String parentReplyId, String editSourceId) {
    }

    @Select("""
            SELECT message_id AS messageId, conversation_id AS conversationId, parent_message_id AS parentMessageId,
                parent_reply_id AS parentReplyId, edit_source_id AS editSourceId
            FROM chat_turn_links WHERE conversation_id = #{conversationId}
            """)
    List<Link> links(String conversationId);

    @Insert("""
            INSERT INTO chat_turn_links (message_id, conversation_id, parent_message_id, parent_reply_id, edit_source_id)
            VALUES (#{messageId}, #{conversationId}, #{parentMessageId}, #{parentReplyId}, #{editSourceId})
            """)
    void insert(Link link);

    @Select("SELECT message_id FROM chat_active_turns WHERE conversation_id = #{conversationId}")
    String active(String conversationId);

    @Insert("""
            INSERT INTO chat_active_turns (conversation_id, message_id) VALUES (#{conversationId}, #{messageId})
            ON DUPLICATE KEY UPDATE message_id = #{messageId}
            """)
    void choose(String conversationId, String messageId);
}
