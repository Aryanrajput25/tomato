package com.tomato;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.*;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.*;

/** Explicit scratch-provider probe, never included in the application image. */
public class ProviderPreflight {
  static String phase = "configuration";
  static void check(boolean condition, String code) {
    if (!condition) throw new IllegalStateException(code);
  }
  static String env(String name) { return Objects.requireNonNull(System.getenv(name), name); }
  static Connection sql() throws SQLException {
    return DriverManager.getConnection(env("DATABASE_URL"), env("DATABASE_USER"), env("DATABASE_PASSWORD"));
  }
  static void rejected(Statement s, String query) throws SQLException {
    try { s.executeUpdate(query); } catch (SQLException expected) {
      if (expected instanceof SQLIntegrityConstraintViolationException || expected.getErrorCode()==3819) return;
      throw expected;
    }
    throw new IllegalStateException("CONSTRAINT_NOT_ENFORCED");
  }
  public static void main(String[] args) throws Exception {
    Map<String,Object> report = new LinkedHashMap<>();
    report.put("timestamp", java.time.Instant.now().toString());
    try {
      check("true".equals(System.getenv("PROVIDER_PREFLIGHT_ISOLATED")), "ISOLATED_EMPTY_DATABASE_REQUIRED");
      check(env("DATABASE_URL").contains("sslMode=VERIFY_IDENTITY"), "MYSQL_CERTIFICATE_VERIFICATION_REQUIRED");
      phase = "mysql_tls_version";
      try (var c=sql(); var s=c.createStatement()) {
        try(var r=s.executeQuery("SELECT VERSION(), @@version_comment, @@transaction_isolation")) {
          r.next(); String version=r.getString(1), comment=r.getString(2);
          check(!version.toLowerCase().contains("mariadb") && !version.toLowerCase().contains("tidb")
              && !comment.toLowerCase().contains("tidb"), "ACTUAL_MYSQL_REQUIRED");
          String[] v=version.split("[.\\-]");
          check(Integer.parseInt(v[0])==8 && (Integer.parseInt(v[1])>0 || Integer.parseInt(v[2])>=16), "SUPPORTED_MYSQL_8_REQUIRED");
          report.put("mysql_version",version);
        }
        try(var r=s.executeQuery("SHOW SESSION STATUS LIKE 'Ssl_cipher'")) {
          check(r.next() && !r.getString(2).isBlank(),"MYSQL_TLS_REQUIRED");
          report.put("mysql_tls",true);
        }
        try(var r=s.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='users'")) {
          r.next(); if(r.getInt(1)>0) try(var users=s.executeQuery("SELECT COUNT(*) FROM users")) {
            users.next(); check(users.getInt(1)==0,"NONEMPTY_DATABASE_PRESERVED");
          }
        }
      }
      phase="flyway";
      var migration=Flyway.configure().dataSource(env("DATABASE_URL"),env("DATABASE_USER"),env("DATABASE_PASSWORD")).load();
      migration.migrate(); migration.validate(); report.put("flyway_valid",true);
      phase="mysql_constraints";
      String customer=UUID.randomUUID().toString(), rider=UUID.randomUUID().toString(), restaurant=UUID.randomUUID().toString(), order=UUID.randomUUID().toString();
      try(var c=sql();var s=c.createStatement()) {
        c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        c.setAutoCommit(false);
        try {
          s.executeUpdate("INSERT INTO users(id,role) VALUES ('"+customer+"','CUSTOMER'),('"+rider+"','RIDER'),('"+restaurant+"','RESTAURANT')");
          s.executeUpdate("INSERT INTO restaurants(id,lat,lng) VALUES ('"+restaurant+"',12.9,77.5)");
          s.executeUpdate("INSERT INTO riders(id,capacity) VALUES ('"+rider+"',1)");
          rejected(s,"UPDATE riders SET reserved=2 WHERE id='"+rider+"'");
          s.executeUpdate("INSERT INTO orders(id,customer_id,restaurant_id,total,units,lat,lng) VALUES ('"+order+"','"+customer+"','"+restaurant+"',250,1,12.9,77.5)");
          rejected(s,"UPDATE orders SET customer_id='missing-parent' WHERE id='"+order+"'");
          s.executeUpdate("INSERT INTO offers(id,order_id,rider_id,units,expires_at) VALUES ('"+UUID.randomUUID()+"','"+order+"','"+rider+"',1,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 30 SECOND))");
          rejected(s,"INSERT INTO offers(id,order_id,rider_id,units,expires_at) VALUES ('"+UUID.randomUUID()+"','"+order+"','"+rider+"',1,DATE_ADD(CURRENT_TIMESTAMP(6),INTERVAL 30 SECOND))");
          s.executeUpdate("INSERT INTO assignments(order_id,rider_id,units) VALUES ('"+order+"','"+rider+"',1)");
          rejected(s,"INSERT INTO assignments(order_id,rider_id,units) VALUES ('"+order+"','"+rider+"',1)");
        } finally { c.rollback(); }
      }
      report.put("capacity_check_foreign_keys_pending_unique_assignment_unique",true);
      phase="mysql_row_locks";
      try(var c=sql();var s=c.createStatement()) {
        s.executeUpdate("INSERT INTO users(id,role) VALUES ('"+rider+"','RIDER')");
        try {
          s.executeUpdate("INSERT INTO riders(id,capacity) VALUES ('"+rider+"',1)");
          try(var a=sql();var b=sql();var sa=a.createStatement();var sb=b.createStatement()) {
            a.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            b.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            a.setAutoCommit(false);b.setAutoCommit(false);
            try {
              sa.executeQuery("SELECT id FROM riders WHERE id='"+rider+"' FOR UPDATE").close();
              try(var r=sb.executeQuery("SELECT id FROM riders WHERE id='"+rider+"' FOR UPDATE SKIP LOCKED")) { check(!r.next(),"ROW_LOCK_NOT_ENFORCED"); }
            } finally {a.rollback();b.rollback();}
          }
        } finally {
          s.executeUpdate("DELETE FROM riders WHERE id='"+rider+"'");
          s.executeUpdate("DELETE FROM users WHERE id='"+rider+"'");
        }
      }
      report.put("row_lock_skip_locked",true);
      phase="redis_tls_geo_lua_streams_pubsub";
      var standalone=new RedisStandaloneConfiguration(env("REDIS_HOST"),Integer.parseInt(env("REDIS_PORT")));
      standalone.setUsername(System.getenv().getOrDefault("SPRING_DATA_REDIS_USERNAME","default"));
      standalone.setPassword(env("REDIS_PASSWORD"));
      var client=LettuceClientConfiguration.builder().commandTimeout(Duration.ofSeconds(5)).useSsl().and().build();
      var factory=new LettuceConnectionFactory(standalone,client);
      factory.afterPropertiesSet();factory.start();
      var template=new StringRedisTemplate(factory);
      var redis=new Redis(template);
      String prefix="tomato:probe:"+UUID.randomUUID();
      List<String> keys=List.of(prefix+":geo",prefix+":location",prefix+":seen",prefix+":stream");
      var listener=new RedisMessageListenerContainer();listener.setConnectionFactory(factory);
      var latch=new CountDownLatch(1);
      listener.addMessageListener((m,p)->{if("probe".equals(Redis.text(m.getBody())))latch.countDown();},new ChannelTopic(prefix));
      try {
        check(redis.lua("redis.call('GEOADD',KEYS[1],ARGV[2],ARGV[1],ARGV[3]); redis.call('SET',KEYS[2],ARGV[3],'EX',60); redis.call('ZADD',KEYS[3],ARGV[4],ARGV[3]); return 1",keys.subList(0,3),"12.9","77.5","rider",Long.toString(System.currentTimeMillis()))==1,"LUA_FAILED");
        check(Redis.array(redis.command("GEOSEARCH",keys.get(0),"FROMLONLAT","77.5","12.9","BYRADIUS","1","km","ASC")).stream().anyMatch(v->"rider".equals(Redis.text(v))),"GEO_FAILED");
        check("rider".equals(template.opsForValue().multiGet(List.of(keys.get(1))).get(0)) && template.getExpire(keys.get(1))>0,"MGET_TTL_FAILED");
        redis.command("XGROUP","CREATE",keys.get(3),"probe","0","MKSTREAM");
        String id=Redis.text(redis.command("XADD",keys.get(3),"*","order_id","probe"));
        var records=template.opsForStream().read(Consumer.from("probe","one"),StreamReadOptions.empty().count(1),StreamOffset.create(keys.get(3),ReadOffset.lastConsumed()));
        check(records!=null && records.size()==1,"STREAM_READ_FAILED");
        var claim=Redis.array(redis.command("XAUTOCLAIM",keys.get(3),"probe","two","0","0-0","COUNT","1"));
        check(claim.size()>1 && Redis.array(claim.get(1)).size()==1,"STREAM_RECOVERY_FAILED");
        check(((Number)redis.command("XACK",keys.get(3),"probe",id)).longValue()==1,"STREAM_ACK_FAILED");
        check(((Number)redis.command("XDEL",keys.get(3),id)).longValue()==1,"STREAM_DELETE_FAILED");
        listener.afterPropertiesSet();listener.start();
        for(int i=0;i<20 && latch.getCount()>0;i++) {template.convertAndSend(prefix,"probe");latch.await(100,TimeUnit.MILLISECONDS);}
        check(latch.getCount()==0,"PUBSUB_FAILED");
        report.put("redis_tls_geo_lua_mget_ttl_streams_recovery_pubsub",true);
      } finally {listener.stop();template.delete(keys);factory.destroy();}
      report.put("passed",true);
    } catch(Exception e) {
      report.put("passed",false);report.put("failed_phase",phase);report.put("failure_type",e.getClass().getSimpleName());
      if(e instanceof IllegalStateException && e.getMessage()!=null && e.getMessage().matches("[A-Z0-9_]+")) report.put("failed_check",e.getMessage());
      if(e instanceof SQLException se) {report.put("sql_state",se.getSQLState());report.put("sql_error_code",se.getErrorCode());}
    }
    Files.createDirectories(Path.of("reports"));
    new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(Path.of("reports/provider-preflight.json").toFile(),report);
    System.out.println("Provider preflight: "+(Boolean.TRUE.equals(report.get("passed"))?"PASS":"FAIL at "+phase)+"; sanitized report saved.");
    if(!Boolean.TRUE.equals(report.get("passed"))) System.exit(1);
  }
}
