package com.kk.aiimagegeneratorbackend.mapper;

import java.util.List;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import com.kk.aiimagegeneratorbackend.model.ImageJob;

@Mapper
public interface ImageJobMapper {

    String FIELDS = """
            id, employee_id AS employeeId, parent_id AS parentId, scene_id AS sceneId, fabric_id AS fabricId,
            sheer_id AS sheerId, model, ratio, resolution, prompt, region, status,
            result_url AS resultUrl, error, created_at AS createdAt, next_at AS nextAt
            """;

    @Select("SELECT resolution FROM image_jobs WHERE 1 = 0")
    String checkResolutionColumn();

    @Update("ALTER TABLE image_jobs ADD COLUMN resolution VARCHAR(8) NOT NULL DEFAULT 'standard'")
    void addResolutionColumn();

    @Select("""
            SELECT IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = SCHEMA()
            AND UPPER(TABLE_NAME) = 'IMAGE_JOBS' AND UPPER(COLUMN_NAME) = 'SCENE_ID'
            """)
    String sceneNullable();

    @Update("ALTER TABLE image_jobs MODIFY COLUMN scene_id VARCHAR(36) NULL")
    void allowEmptyScene();

    @Insert("""
            INSERT INTO image_jobs (id, employee_id, parent_id, scene_id, fabric_id, sheer_id,
                                    model, ratio, resolution, prompt, region, status, created_at, next_at)
            VALUES (#{id}, #{employeeId}, #{parentId}, #{sceneId}, #{fabricId}, #{sheerId},
                    #{model}, #{ratio}, #{resolution}, #{prompt}, #{region}, #{status}, #{createdAt}, #{nextAt})
            """)
    void insert(ImageJob job);

    @Select("SELECT " + FIELDS + " FROM image_jobs WHERE employee_id = #{employeeId} AND id = #{id}")
    ImageJob find(String employeeId, String id);

    @Select("""
            <script>
            SELECT
            """ + FIELDS + """
            FROM image_jobs WHERE employee_id = #{employeeId} AND scene_id IS NOT NULL
            <if test="beforeId != null">
                AND (created_at &lt; #{beforeAt} OR (created_at = #{beforeAt} AND id &lt; #{beforeId}))
            </if>
            ORDER BY created_at DESC, id DESC LIMIT 40
            </script>
            """)
    List<ImageJob> history(String employeeId, Long beforeAt, String beforeId);

    @Select("SELECT " + FIELDS + """
            FROM image_jobs WHERE status IN ('QUEUED', 'SAVING') AND next_at <= #{now}
            AND (scene_id IS NOT NULL OR EXISTS (SELECT 1 FROM chat_image_turns WHERE job_id = image_jobs.id))
            ORDER BY next_at, id LIMIT 12
            """)
    List<ImageJob> due(long now);

    @Update("UPDATE image_jobs SET status = 'SUBMITTING', model = #{model} WHERE id = #{id} AND status = 'QUEUED'")
    int claim(String id, String model);

    @Update("UPDATE image_jobs SET status = 'SAVING', result_url = #{url}, next_at = #{nextAt} WHERE id = #{id}")
    void saving(String id, String url, long nextAt);

    @Update("UPDATE image_jobs SET next_at = #{nextAt} WHERE id = #{id}")
    void postpone(String id, long nextAt);

    @Update("UPDATE image_jobs SET status = 'COMPLETED', result_url = NULL WHERE id = #{id}")
    void complete(String id);

    @Update("UPDATE image_jobs SET status = 'FAILED', error = #{error}, result_url = NULL WHERE id = #{id}")
    void fail(String id, String error);

    @Update("""
            UPDATE image_jobs SET status = 'FAILED', error = #{error}
            WHERE status IN ('SUBMITTING', 'RUNNING')
            """)
    void interruptSubmissions(String error);
}
