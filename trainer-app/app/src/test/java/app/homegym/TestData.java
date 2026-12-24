package app.homegym;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/** Made-up data from src/test/resources, written by tools/make_test_data.py. */
final class TestData {
    static JSONObject read(String name) {
        try(InputStream in=TestData.class.getResourceAsStream("/"+name)) {
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] b=new byte[65536];
            for(int n;(n=in.read(b))>0;)out.write(b,0,n);
            return new JSONObject(new String(out.toByteArray(),"UTF-8"));
        } catch(Exception e){throw new AssertionError(name,e);}
    }
}
