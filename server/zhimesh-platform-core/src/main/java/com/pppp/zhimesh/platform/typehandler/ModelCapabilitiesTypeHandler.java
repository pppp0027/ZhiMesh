package com.pppp.zhimesh.platform.typehandler;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.pppp.zhimesh.platform.model.ModelCapabilities;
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
 * Persists {@link ModelCapabilities} as canonical snake_case PostgreSQL {@code jsonb}.
 */
@MappedJdbcTypes({JdbcType.JAVA_OBJECT})
@MappedTypes({ModelCapabilities.class})
public class ModelCapabilitiesTypeHandler extends BaseTypeHandler<ModelCapabilities> {

    public static final ObjectMapper SNAKE_CASE_MAPPER = new ObjectMapper()
            .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, ModelCapabilities parameter, JdbcType jdbcType)
            throws SQLException {
        PGobject jsonObject = new PGobject();
        jsonObject.setType("jsonb");
        try {
            jsonObject.setValue(SNAKE_CASE_MAPPER.writeValueAsString(parameter));
            ps.setObject(i, jsonObject);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize ModelCapabilities to jsonb", e);
        }
    }

    @Override
    public ModelCapabilities getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName));
    }

    @Override
    public ModelCapabilities getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex));
    }

    @Override
    public ModelCapabilities getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex));
    }

    private ModelCapabilities parse(String jsonSource) {
        if (StringUtils.isBlank(jsonSource)) {
            return new ModelCapabilities();
        }
        try {
            ModelCapabilities caps = SNAKE_CASE_MAPPER.readValue(jsonSource, ModelCapabilities.class);
            return caps == null ? new ModelCapabilities() : caps;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to deserialize ModelCapabilities from jsonb", e);
        }
    }
}
