package app.homegym;

import app.homegym.Model.Move;
import app.homegym.Model.Plan;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** A reversible practice substitution. Never alters the household recipe or set identities. */
final class PracticeMoves {
    private PracticeMoves() {}

    static JSONObject catalogue(Map<String,JSONObject> movements) throws org.json.JSONException {
        JSONObject out=new JSONObject();
        for(Map.Entry<String,JSONObject> e:movements.entrySet()){
            JSONObject m=e.getValue(),status=m.optJSONObject("compatibilityStatus");
            if(PiPlans.REST.equals(e.getKey()) || !"published".equals(m.opt("publishState"))
                    || status==null || !"supported".equals(status.opt("status"))
                    || m.optBoolean("hiddenInMovePicker") || m.optBoolean("isGeneric")
                    || !(m.opt("isTwoSided") instanceof Boolean)
                    || !(m.opt("countReps") instanceof Boolean)
                    || !(m.opt("onMachine") instanceof Boolean))continue;
            boolean counts=m.optBoolean("countReps"),cables=m.optBoolean("onMachine");
            if(!PiPlans.loggable(m,counts?1:0))continue;
            String name=m.optString("name","").trim();
            if(name.isEmpty() || name.length()>160)continue;
            String asset=m.isNull("imageAssetId")?"":m.optString("imageAssetId");
            JSONObject value=new JSONObject().put("name",name)
                    .put("asset",Model.Roster.identifier(asset)?asset:"")
                    .put("sides",m.optBoolean("isTwoSided")).put("counts",counts).put("cables",cables);
            for(String label:new String[]{"family","bodyRegion","muscleGroups"})
                if(!m.isNull(label))value.put(label,m.get(label));
            JSONObject machine=m.optJSONObject("onMachineInfo");
            if(machine!=null && !machine.isNull("accessory"))value.put("accessory",machine.optString("accessory"));
            out.put(e.getKey(),value);
        }
        return out;
    }

    private static boolean shared(JSONObject a,JSONObject b,String field) {
        return !a.isNull(field) && !a.optString(field).isEmpty() && a.optString(field).equals(b.optString(field));
    }

    private static int points(JSONObject a,JSONObject b) {
        int p=shared(a,b,"family")?100:0;
        if(shared(a,b,"bodyRegion"))p+=6;
        if(shared(a,b,"accessory"))p+=3;
        if(a.optBoolean("sides")==b.optBoolean("sides"))p+=4;
        if(a.optBoolean("counts")==b.optBoolean("counts"))p+=2;
        JSONArray muscles=a.optJSONArray("muscleGroups"),other=b.optJSONArray("muscleGroups");
        if(muscles!=null && other!=null)for(int i=0;i<muscles.length();i++)
            for(int j=0;j<other.length();j++)if(muscles.optString(i).equals(other.optString(j))){p+=20;break;}
        return p;
    }

    static List<Move> choices(JSONObject catalog,Plan[] library,Move original,Move active,boolean all) {
        List<Move> result=new ArrayList<>();
        result.add(original);
        if(!active.movementId.equals(original.movementId))result.add(active);
        if(catalog==null)return result;
        JSONObject origin=catalog.optJSONObject(original.movementId);
        if(origin==null)return result;
        // Use a real local prescription if the replacement switches between reps and time.
        Map<String,Move> exemplars=new HashMap<>();
        for(Plan plan:library)for(Move m:plan.moves)if(!exemplars.containsKey(m.movementId)
                && m.sets==1 && !m.name.endsWith("(Left)") && !m.name.endsWith("(Right)"))
            exemplars.put(m.movementId,m);
        Map<String,Integer> scores=new HashMap<>();
        List<Move> candidates=new ArrayList<>();
        for(java.util.Iterator<String> keys=catalog.keys();keys.hasNext();){
            String key=keys.next();
            if(key.equals(original.movementId) || key.equals(active.movementId))continue;
            JSONObject meta=catalog.optJSONObject(key);
            if(meta==null)continue;
            int rank=points(origin,meta);
            if(!all && rank<20)continue;
            boolean counted=meta.optBoolean("counts");
            Move basis=original;
            if((original.target>0)!=counted){
                basis=exemplars.get(key);
                if(basis==null || (basis.target>0)!=counted)continue;
            }
            boolean sided=meta.optBoolean("sides");
            if(sided && basis.target>500)continue;
            Move choice=new Move(meta.optString("name"),1,basis.target,0,key,meta.optString("asset"),
                    basis.seconds,original.restSeconds,100,!meta.optBoolean("cables") || !counted,sided);
            scores.put(key,rank);
            candidates.add(choice);
        }
        Collections.sort(candidates,(a,b)->{
            int order=all?0:Integer.compare(scores.get(b.movementId),scores.get(a.movementId));
            if(order==0)order=a.name.compareToIgnoreCase(b.name);
            return order!=0?order:a.movementId.compareTo(b.movementId);
        });
        result.addAll(candidates);
        return result;
    }

    static Plan swap(Plan source,Plan current,int first,int stride,int count,Move selected) {
        if(current.moves.length!=source.moves.length || first<0 || stride<1 || count<1
                || first+(long)(count-1)*stride>=current.moves.length)
            throw new IllegalArgumentException("Unknown set");
        Move[] steps=current.moves.clone();
        for(int i=0;i<count;i++){
            int step=first+i*stride;
            Move from=source.moves[step];
            if(!from.movementId.equals(source.moves[first].movementId) || from.sets!=1)
                throw new IllegalArgumentException("Different source exercises");
            steps[step]=selected.movementId.equals(from.movementId)?from:
                new Move(selected.name,1,selected.target,0,selected.movementId,selected.assetId,
                        selected.seconds,from.restSeconds,selected.weightPercentage,selected.unweighted,selected.perSide);
        }
        for(int i=0;i<steps.length;i++)if(steps[i]!=source.moves[i])
            return new Plan(source.name,source.id,source.assetId,source.durationSeconds,source.targetArea,source.kind,"",steps);
        return source;
    }
}
