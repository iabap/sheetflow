package com.sheetflow.excel;

import com.sheetflow.excel.FlowEngine.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ParsedSourceTest {
    @TempDir Path dir;
    @Test void cachePreservesTypedValuesOriginsAndRechecksHeaderAndAliases()throws Exception{
        var path=dir.resolve("rows");
        var parsed=new ParsedSource(path,4096);
        var file=new Upload("test.csv","Title,\nCode,Amount\n001,1.50\n002,0\n".getBytes(),parsed);
        var files=List.of(List.of(file));
        var plan=new Plan(List.of(new Source("a","",2)),List.of(),List.of(new Output("b","a",List.of())),"",List.of());
        var original=new FlowEngine();
        var first=original.run(plan,files);
        assertNull(first.error());
        assertTrue(Files.exists(path));
        var again=new FlowEngine();
        assertEquals(first,again.run(plan,files));
        assertEquals(original.auditTable("a"),again.auditTable("a"));
        var invalid=Files.readAllBytes(path);
        invalid[3]=77;
        Files.write(path,invalid);
        assertEquals(first,new FlowEngine().run(plan,files));
        var rules=new RuntimeOverrides.Overrides(Map.of("a",new RuntimeOverrides.SourceOverride(2,Map.of("Code","ID"))),false);
        assertEquals(List.of("ID","Amount"),new FlowEngine(rules).run(plan,files).outputs().get(0).fields());
        var changed=new RuntimeOverrides.Overrides(Map.of("a",new RuntimeOverrides.SourceOverride(1,Map.of())),false);
        assertNotNull(new FlowEngine(changed).run(plan,files).error());
    }
}
