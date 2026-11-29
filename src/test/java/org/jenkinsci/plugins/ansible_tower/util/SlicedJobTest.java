package org.jenkinsci.plugins.ansible_tower.util;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SlicedJobTest {
    @Test
    void slicedLaunchUsesWorkflowStatusLogsResultAndCancellation() throws Exception {
        AtomicInteger ordinaryJobRequests=new AtomicInteger();
        AtomicInteger launches=new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean canceled=new java.util.concurrent.atomic.AtomicBoolean();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v2/ping/",e->respond(e,200,"{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/job_templates/12/launch/",e->{launches.incrementAndGet();respond(e,201,"{\"id\":42,\"type\":\"workflow_job\"}");});
        server.createContext("/api/v2/workflow_jobs/42/",e->{
            if(e.getRequestURI().getPath().endsWith("/workflow_nodes/")) respond(e,200,page(node(1,43,"job","successful")));
            else if(e.getRequestURI().getPath().endsWith("/cancel/")) {
                if(e.getRequestMethod().equals("GET")) respond(e,200,"{\"can_cancel\":"+!canceled.get()+"}");
                else {canceled.set(true);respond(e,202,"{}");}
            }
            else respond(e,200,"{\"id\":42,\"status\":\"successful\",\"failed\":false,\"finished\":\"2026-01-01\"}");
        });
        server.createContext("/api/v2/jobs/42/",e->{ordinaryJobRequests.incrementAndGet();respond(e,404,"{}");});
        server.createContext("/api/v2/jobs/43/job_events/",e->respond(e,200,"{\"next\":null,\"results\":[{\"id\":1,\"stdout\":\"slice output\"}]}"));
        server.start();
        try {
            TowerConnector connector=connector(server);connector.setGetWorkflowChildLogs(true);
            TowerJob job=connector.launchTemplate(12,null,null,null,null,null,null,null,null,"job");
            assertEquals("workflow",job.getTemplateType());assertEquals(42L,job.getJobID());
            assertTrue(job.isComplete());assertTrue(job.wasSuccessful());
            assertTrue(job.getLogs().toString().contains("slice output"));job.cancelJob();
            assertEquals(0,ordinaryJobRequests.get());assertEquals(1,launches.get());
            assertEquals(42L,connector.submitTemplate(12,null,null,null,null,null,null,null,null,"job"));
        } finally {server.stop(0);}
    }

    @Test
    void nestedSliceWorkflowsImportChildLogsWithoutDuplicates() throws Exception {
        AtomicInteger childEvents=new AtomicInteger();
        HttpServer server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/api/v2/ping/",e->respond(e,200,"{\"version\":\"3.8.0\"}"));
        server.createContext("/api/v2/workflow_jobs/7/workflow_nodes/",e->respond(e,200,page(node(1,8,"workflow_job","successful"))));
        server.createContext("/api/v2/workflow_jobs/8/workflow_nodes/",e->respond(e,200,page(node(2,9,"job","successful"))));
        server.createContext("/api/v2/jobs/9/job_events/",e->{childEvents.incrementAndGet();respond(e,200,"{\"next\":null,\"results\":[{\"id\":3,\"stdout\":\"nested slice output\"}]}" );});
        server.start();
        try {
            TowerConnector connector=connector(server);connector.setGetWorkflowChildLogs(true);
            Vector<String> first=connector.getLogEventsOnce(7,"workflow");
            assertTrue(first.toString().contains("nested slice output"));
            assertTrue(connector.getLogEventsOnce(7,"workflow").isEmpty());assertEquals(1,childEvents.get());
        } finally {server.stop(0);}
    }

    private static TowerConnector connector(HttpServer server) {
        return new TowerConnector("http://127.0.0.1:"+server.getAddress().getPort(),null,null,"token",false,false);
    }
    private static String node(long nodeId,long jobId,String type,String status) {
        return "{\"id\":"+nodeId+",\"summary_fields\":{\"job\":{\"id\":"+jobId+",\"name\":\"slice\",\"type\":\""+type+"\",\"status\":\""+status+"\"},\"unified_job_template\":{\"unified_job_type\":\"job\"}}}";
    }
    private static String page(String node){return "{\"next\":null,\"results\":["+node+"]}";}
    private static void respond(HttpExchange exchange,int status,String value) throws IOException {
        byte[] bytes=value.getBytes(StandardCharsets.UTF_8);exchange.sendResponseHeaders(status,bytes.length);
        try(var output=exchange.getResponseBody()){output.write(bytes);}
    }
}
