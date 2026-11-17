package dev.deepal.toolbox.autoscale;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** Immutable, validated per-package settings. A missing list and an explicitly empty list differ. */
final class AutoScaleRules {
    static final class Rule {
        final String packageName,appLabel;
        final int scalePercent;
        Rule(String pkg,String label,int percent) {
            if(pkg==null || !pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))throw new IllegalArgumentException("应用包名无效");
            if(percent<25 || percent>200)throw new IllegalArgumentException("缩放范围为 25%–200%，请使用整数");
            if(label!=null && label.length()>512)throw new IllegalArgumentException("应用名称过长");
            packageName=pkg;appLabel=label==null || label.isEmpty()?pkg:label;scalePercent=percent;
        }
    }
    final List<Rule> values;
    private AutoScaleRules(List<Rule> values){this.values=Collections.unmodifiableList(new ArrayList<>(values));}
    static AutoScaleRules empty(){return new AutoScaleRules(Collections.emptyList());}
    static AutoScaleRules single(String pkg,String label,int percent) {
        if(percent<25 || percent>200)throw new IllegalArgumentException("缩放范围为 25%–200%");
        return pkg==null || pkg.isEmpty()?empty():new AutoScaleRules(Collections.singletonList(new Rule(pkg,label,percent)));
    }
    static AutoScaleRules parse(String json)throws Exception {
        if(json==null || json.length()>262144)throw new IllegalArgumentException("应用缩放列表无效或过长");
        JSONArray array=new JSONArray(json);
        if(array.length()>512)throw new IllegalArgumentException("应用缩放列表过长");
        List<Rule> rules=new ArrayList<>();Set<String> packages=new HashSet<>();
        for(int i=0;i<array.length();i++) {
            JSONObject item=array.getJSONObject(i);
            Object pkg=item.get("packageName");if(!(pkg instanceof String))throw new IllegalArgumentException("应用包名无效");
            Object percent=item.has("scalePercent")?item.get("scalePercent"):Integer.valueOf(100);
            if(!(percent instanceof Number) || ((Number)percent).doubleValue()!=((Number)percent).intValue())throw new IllegalArgumentException("缩放比例必须是整数");
            Object label=item.has("appLabel")?item.get("appLabel"):pkg;
            if(!(label instanceof String))throw new IllegalArgumentException("应用名称无效");
            Rule rule=new Rule((String)pkg,(String)label,((Number)percent).intValue());
            if(!packages.add(rule.packageName))throw new IllegalArgumentException("应用列表不能重复");
            rules.add(rule);
        }
        return new AutoScaleRules(rules);
    }
    void rejectOwner(String owner){for(Rule rule:values)if(rule.packageName.equals(owner))throw new IllegalArgumentException("请选择其他应用");}
    boolean isEmpty(){return values.isEmpty();}
    Rule first(){return isEmpty()?null:values.get(0);}
    Rule find(String pkg){for(Rule rule:values)if(rule.packageName.equals(pkg))return rule;return null;}
    JSONArray json()throws Exception {
        JSONArray array=new JSONArray();
        for(Rule rule:values)array.put(new JSONObject().put("packageName",rule.packageName).put("appLabel",rule.appLabel).put("scalePercent",rule.scalePercent));
        return array;
    }
}
