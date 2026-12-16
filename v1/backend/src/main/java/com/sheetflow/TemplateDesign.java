package com.sheetflow;

import com.sheetflow.excel.*;
import com.sheetflow.excel.SourceProfiler.*;
import com.sheetflow.excel.WorkbookView.*;
import java.io.IOException;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

// Extract structural observations for the model and for local coverage checks.
// This class never selects a source, chooses a grouping, or constructs an assistant reply.
final class TemplateDesign {
    private static final Pattern SPACE=Pattern.compile("[\\s\\p{Z}]+");
    private static final Pattern TOKEN=Pattern.compile("(?:\\{\\{([^{}]{1,80})}}|\\$\\{([^{}]{1,80})})");
    private static final Pattern TOTAL=Pattern.compile("(?i)^(?:合计|总计|小计|grand total|total|subtotal)[:：]?$");
    private static final Pattern ADDITIVE=Pattern.compile("(?i).*(?:金额|数量|件数|总额|费用|工时|重量|销量|amount|quantity|qty|hours|cost)$");
    private static final Pattern OPTIONAL=Pattern.compile("(?i)^(?:备注栏?|批注|签名|签字|notes?|remarks?|comments?|signature)$");
    static String key(String s){
        return SPACE.matcher(Normalizer.normalize(s,Normalizer.Form.NFKC)).replaceAll("").toLowerCase(Locale.ROOT);
    }
    static boolean writable(String text){
        String t=text.strip();
        return t.isEmpty()||TOKEN.matcher(t).matches()||t.matches("(?i)^x{2,}.*")&&!t.matches(".*(合计|小计|总计|汇总).*");
    }
    private static String column(String cell){return cell.replaceAll("[0-9]+$","");}
    record Region(int page,String sheet,int row,String mode,Map<String,String> targets){
        boolean detail(){return "rows".equals(mode);}
    }
    record Survey(List<Region> regions,List<Region> unmatched,boolean unresolved){
        List<Map<String,Object>> coordinates(){
            return java.util.stream.Stream.concat(regions.stream(),unmatched.stream()).limit(40).map(r->Map.<String,Object>of(
                    "sheet",r.page,"row",r.row,"kind",r.detail()?"detail":"sum".equals(r.mode)?"total":"value","cells",r.targets.keySet())).toList();
        }
    }
    /** Only template cells are inspected here. Fixed labels never leave this class as observations. */
    static Survey scan(WorkbookView view,Collection<String> fields){
        var known=new HashSet<String>();
        fields.forEach(f->known.add(key(f)));
        var regions=new ArrayList<Region>();
        var unmatched=new ArrayList<Region>();
        boolean unresolved=false;
        int page=0;
        for(var sheet:view.sheets()){
            page++;
            if(sheet.truncated())unresolved=true;
            Region previous=null;
            int occupiedThrough=0;
            for(int index=0;index<sheet.lines().size();index++){
                int row=index+1;
                var cells=sheet.lines().get(index).cells();
                var next=index+1<sheet.lines().size()?sheet.lines().get(index+1).cells():List.<Value>of();
                var labels=new ArrayList<Value>();
                boolean total=false,form=false;
                for(var cell:cells){
                    String t=cell.text().strip();
                    if(cell.down()>1)occupiedThrough=Math.max(occupiedThrough,row+cell.down()-1);
                    if(t.isBlank()||t.startsWith("="))continue;
                    if(TOTAL.matcher(t).matches()){total=true;continue;}
                    if(t.endsWith("：")||t.endsWith(":")||TOKEN.matcher(t).matches()){form=true;continue;}
                    if(cell.down()==1&&cell.across()==1&&t.length()<=80)labels.add(cell);
                }
                if(total){
                    if(previous!=null){
                        var totals=new LinkedHashMap<String,String>();
                        for(var cell:cells)if(cell.text().isBlank()){
                            String label=previous.targets.get(column(cell.address())+previous.row);
                            if(label!=null&&ADDITIVE.matcher(key(label)).matches())totals.put(cell.address(),label);
                        }
                        if(!totals.isEmpty())regions.add(new Region(page,sheet.name(),row,"sum",totals));
                        else if(cells.stream().anyMatch(c->c.text().isBlank())&&cells.stream().noneMatch(c->c.text().startsWith("=")))unresolved=true;
                    }else if(cells.stream().noneMatch(c->c.text().startsWith("=")))unresolved=true;
                    previous=null;
                    continue;
                }
                boolean header=!form&&!next.isEmpty()&&(labels.size()>=2||sheet.widths().size()==1&&labels.size()==1);
                if(header&&next.stream().allMatch(c->c.text().isBlank()||c.text().startsWith("="))){
                    var targets=new LinkedHashMap<String,String>();
                    if(occupiedThrough<=row&&next.stream().noneMatch(c->c.across()>1||c.down()>1)){
                        var blank=new HashSet<String>();
                        for(var c:next)if(c.text().isBlank())blank.add(c.address());
                        for(var label:labels){
                            String cell=column(label.address())+(row+1);
                            // Leave space for handwritten notes and signatures unless an
                            // actual source field exists. Explicit instructions still win.
                            String name=key(label.text());
                            if(!known.contains(name)&&OPTIONAL.matcher(name).matches())continue;
                            if(blank.contains(cell))targets.put(cell,label.text().strip());
                        }
                    }
                    if(!targets.isEmpty()&&targets.values().stream().anyMatch(t->known.contains(key(t)))){
                        previous=new Region(page,sheet.name(),row+1,"rows",targets);
                        regions.add(previous);
                    }else if(labels.size()>1||labels.stream().anyMatch(c->known.contains(key(c.text())))){
                        unresolved=true;
                        if(targets.size()>=2)unmatched.add(new Region(page,sheet.name(),row+1,"rows",targets));
                    }
                    continue;
                }
                // A single-value target needs a placeholder or the adjacent cell of a label.
                // Do not extrapolate a label over the entire blank part of a row.
                for(int i=0;i<cells.size();i++){
                    var c=cells.get(i);
                    String t=c.text().strip();
                    if(t.isBlank()||t.startsWith("="))continue;
                    var token=TOKEN.matcher(t);
                    String name,cell;
                    if(token.matches()){
                        name=token.group(1)!=null?token.group(1):token.group(2);
                        cell=c.address();
                    }else{
                        if(i+1>=cells.size()||!writable(cells.get(i+1).text())||TOKEN.matcher(cells.get(i+1).text().strip()).matches())continue;
                        boolean colon=t.endsWith(":")||t.endsWith("：");
                        name=colon?t.substring(0,t.length()-1).strip():t;
                        if(!colon&&(!known.contains(key(name))||labels.size()>1&&!form))continue;
                        cell=cells.get(i+1).address();
                    }
                    if(known.contains(key(name)))regions.add(new Region(page,sheet.name(),row,"first",Map.of(cell,name)));
                    else{
                        unresolved=true;
                        if(token.matches())unmatched.add(new Region(page,sheet.name(),row,"first",Map.of(cell,name)));
                    }
                }
            }
        }
        return new Survey(regions,unmatched,unresolved);
    }

    record Evidence(List<List<Object>> matches,boolean truncated,Map<String,Object> headerCombinations){}
    static Evidence evidence(AgentWorkspaceService.Workspace ws,Profile profile,Survey survey)throws IOException{
        record Column(int source,ColumnStats stats){}
        var columns=new HashMap<String,List<Column>>();
        for(var source:profile.sources())for(var col:source.columns())
            columns.computeIfAbsent(key(col.name()),k->new ArrayList<>()).add(new Column(source.source(),col));
        var matches=new ArrayList<List<Object>>();
        var headers=new LinkedHashSet<String>();
        for(var region:survey.regions())for(var target:region.targets().entrySet()){
            var candidates=columns.getOrDefault(key(target.getValue()),List.of());
            // Include alternatives together, never present a truncated set as a unique match.
            if(matches.size()+candidates.size()>96)return new Evidence(matches,true,Map.of());
            for(var column:candidates){
                var col=column.stats();
                matches.add(List.of(region.page(),target.getKey(),column.source(),col.name()));
                if(profile.sources().size()==1&&candidates.size()==1&&"first".equals(region.mode())&&
                        col.distinctCount()>1&&col.nonEmptyCount()==profile.sources().get(0).rowCount())headers.add(col.name());
            }
        }
        Map<String,Object> combinations=Map.of();
        if(headers.size()>=2&&headers.size()<=12){
            var fields=List.copyOf(headers);
            int count=SourceProfiler.headerCombinations(ws.basePlan(),ws.inputs(),ws.basePlan().sources().get(0).name(),fields);
            if(count<=2000)combinations=Map.of("source",1,"fields",fields,"distinctCount",count);
        }
        return new Evidence(matches,false,combinations);
    }
}
