package com.osman.floatingbrowser

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject
import java.nio.file.Files
import java.util.zip.ZipFile

class GroupDiagnosticLogTest{
    @Test fun ringIsBoundedAndIsolated(){
        val log=GroupDiagnosticLog(2,4)
        log.add("root1","child","phase","READY",1)
        log.add("root2","other","phase","BUSY",2)
        log.add("root1","child","command","WAIT",3)
        log.add("root1","child","decision","secret arbitrary text",4)
        val a=log.snapshot("root1")
        assertEquals(2,a.length());assertEquals(3L,a.getJSONObject(0).getLong("seq"))
        assertEquals("OTHER",a.getJSONObject(1).getString("code"))
        assertEquals(1,log.snapshot("root2").length())
        assertFalse(a.toString().contains("other"))
    }
    @Test fun routesAndZipDoNotExposeRawUrl(){
        val url="https://chatgpt.com/g/g-p-private/c/secret?token=private"
        val route=diagnosticRoute(url)
        assertTrue(route.startsWith("project_chat:"))
        assertFalse(route.contains("private")||route.contains("secret"))
        val dir=Files.createTempDirectory("diag-test").toFile()
        try{
            val zip=writeDiagnosticZip(dir,JSONObject().put("route",route),1234)
            ZipFile(zip).use{z->
                val body=z.getInputStream(z.getEntry("diagnostics.json")).bufferedReader().use{it.readText()}
                assertEquals(route,JSONObject(body).getString("route"))
                assertFalse(body.contains(url))
            }
        }finally{dir.deleteRecursively()}
    }
}
