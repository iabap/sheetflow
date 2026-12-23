package com.sheetflow;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

@TestConfiguration
class PlatformDatabase {
    @Bean DriverManagerDataSource dataSource() throws Exception {
        var source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DB_CLOSE_DELAY=-1;NON_KEYWORDS=CURRENT_VALUE","sa","");
        var db=new JdbcTemplate(source);
        // Mirror the production migrations, storing JSON as text to match MySQL JDBC reads.
        for(String script:new String[]{"V1__workbench","V5__flow_templates","V6__flow_layout","V7__platform_upgrade","V8__template_change_note","V9__async_jobs","V10__template_lifecycle_and_security","V11__permission_hardening","V12__user_masking","V13__studio_drafts","V14__model_sample_access","V15__api_tokens","V16__model_limits","V17__assistant_tasks"}){
            var sql=new ClassPathResource("db/migration/"+script+".sql").getContentAsString(StandardCharsets.UTF_8)
                    .replace(" CHARACTER SET ascii","").replace(" COLLATE ascii_bin","").replace(" JSON "," VARCHAR ");
            for(var statement:sql.split(";"))if(!statement.isBlank())db.execute(statement);
        }
        return source;
    }
    @Bean JdbcTemplate jdbcTemplate(DriverManagerDataSource source){return new JdbcTemplate(source);}
}
