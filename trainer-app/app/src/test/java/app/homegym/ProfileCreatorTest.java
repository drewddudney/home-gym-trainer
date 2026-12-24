package app.homegym;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ProfileCreatorTest {
    @Test public void checkMissingProfilesByIdOnlyInACompleteUnambiguousDirectory() throws Exception {
        org.json.JSONArray rows=new org.json.JSONArray();
        org.json.JSONObject directory=new org.json.JSONObject().put("profiles",rows);
        assertFalse(PiClient.profileAbsent(directory,"profile-2"));
        rows.put(new org.json.JSONObject().put("id","profile-1").put("displayName","Updated"));
        assertFalse(PiClient.profileAbsent(directory,"profile-1"));
        assertTrue(PiClient.profileAbsent(directory,"profile-2"));
        rows.put(new org.json.JSONObject().put("id","profile-1"));
        assertFalse(PiClient.profileAbsent(directory,"profile-2"));
    }

    @Rule public final TemporaryFolder privateDir=new TemporaryFolder();

    private ProfileCreator.Pending open(String store,String device,String name,String color) throws IOException {
        return ProfileCreator.Pending.open(privateDir.getRoot(),store,device,name,color);
    }

    @Test public void explicitRetryCanRecoverEachUnconfirmedRequestFromDisk() throws Exception {
        String original=open("lab","device","Lifter A","#112233").id;
        assertTrue(original.matches("profile-hg-[0-9a-f-]{36}"));
        String other=open("lab","device","Lifter B","#112233").id;
        assertNotEquals(original,other);
        ProfileCreator.Pending retry=open("lab","device","Lifter A","#112233");
        assertEquals(original,retry.id);
        retry.confirmed();
        assertEquals(other,open("lab","device","Lifter B","#112233").id);
        assertNotEquals(original,open("lab","device","Lifter A","#112233").id);
    }

    @Test public void onlyAnExactRequestReusesAnId() throws Exception {
        String original=open("lab","device","Lifter","#112233").id;
        assertNotEquals(original,open("pi","device","Lifter","#112233").id);
        assertNotEquals(original,open("lab","other","Lifter","#112233").id);
        assertNotEquals(original,open("lab","device","lifter","#112233").id);
        assertNotEquals(original,open("lab","device","Lifter","#332211").id);
        assertEquals(original,open("lab","device","Lifter","#112233").id);
    }

    @Test public void damagedRequestDoesNotAllocateAnotherIdentity() throws Exception {
        open("lab","device","Lifter","#112233");
        File[] files=privateDir.getRoot().listFiles();
        assertEquals(1,files.length);
        try(FileOutputStream out=new FileOutputStream(files[0])) {out.write(0);}
        assertThrows(IOException.class,()->open("lab","device","Lifter","#112233"));
        assertEquals(1,files[0].length());
    }
}
