package com.pppp.zhimesh.platform.typehandler;

import com.pppp.zhimesh.platform.model.ModelPlatformConfig;
import org.apache.commons.lang3.StringUtils;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.apache.ibatis.type.MappedJdbcTypes;
import org.apache.ibatis.type.MappedTypes;
import org.postgresql.util.PGobject;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Persists {@link ModelPlatformConfig} as canonical snake_case PostgreSQL {@code jsonb}.
 */
@MappedJdbcTypes({JdbcType.JAVA_OBJECT})
@MappedTypes({ModelPlatformConfig.class})
public class ModelPlatformConfigTypeHandler extends BaseTypeHandler<ModelPlatformConfig> {

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, ModelPlatformConfig parameter, JdbcType jdbcType)
            throws SQLException {
        PGobject jsonObject = new PGobject();
        jsonObject.setType("jsonb");
        try {
            jsonObject.setValue(ModelCapabilitiesTypeHandler.SNAKE_CASE_MAPPER.writeValueAsString(parameter));
            ps.setObject(i, jsonObject);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize ModelPlatformConfig to jsonb", e);
        }
    }

    @Override
    public ModelPlatformConfig getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public ModelPlatformConfig getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public ModelPlatformConfig getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    private ModelPlatformConfig parse(String jsonSource) {
        if (StringUtils.isBlank(jsonSource)) {
            return new ModelPlatformConfig();
        }
        try {
            ModelPlatformConfig config = ModelCapabilitiesTypeHandler.SNAKE_CASE_MAPPER
                    .readValue(jsonSource, ModelPlatformConfig.class);
            return config == null ? new ModelPlatformConfig() : config;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize ModelPlatformConfig from jsonb", e);
        }
    }
}
