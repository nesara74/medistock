package com.medinventory;

import jakarta.servlet.http.HttpSession;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Date;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

@RestController
@RequestMapping("/api")
public class ApiController {
  private final JdbcTemplate db;
  public ApiController(JdbcTemplate db) { this.db = db; }

  @Bean CommandLineRunner seedOwner() {
    return args -> {
      Integer count = db.queryForObject("SELECT COUNT(*) FROM app_user", Integer.class);
      if (count != null && count == 0)
        db.update("INSERT INTO app_user(username,password_hash,display_name,role,permission) VALUES(?,?,?,?,?)",
          "owner", hash("owner123"), "Store Owner", "OWNER", "ALL");
      Integer demoWorkerCount = db.queryForObject("SELECT COUNT(*) FROM app_user WHERE username=?", Integer.class, "worker");
      if (demoWorkerCount != null && demoWorkerCount == 0)
        db.update("INSERT INTO app_user(username,password_hash,display_name,role,permission) VALUES(?,?,?,?,?)",
          "worker", hash("worker123"), "Sample Worker", "WORKER", "BOTH");
      Integer racks = db.queryForObject("SELECT COUNT(*) FROM rack", Integer.class);
      if (racks != null && racks == 0) {
        db.update("INSERT INTO rack(rack_name,row_name,shelf_name) VALUES('Rack A','Row 1','Shelf 1')");
        db.update("INSERT INTO rack(rack_name,row_name,shelf_name) VALUES('Rack B','Row 1','Shelf 2')");
      }
      Integer medicines = db.queryForObject("SELECT COUNT(*) FROM medicine", Integer.class);
      if (medicines != null && medicines == 0) {
        List<Map<String,Object>> locations = db.queryForList("SELECT id FROM rack ORDER BY id");
        Long rackA = locations.isEmpty() ? null : ((Number)locations.get(0).get("ID")).longValue();
        Long rackB = locations.size() < 2 ? rackA : ((Number)locations.get(1).get("ID")).longValue();
        db.update("INSERT INTO medicine(name,batch_no,category,quantity,price,cost_price,expiry_date,rack_id) VALUES(?,?,?,?,?,?,?,?)",
          "Paracetamol 500 mg", "SMP-PCM-01", "Tablet", 120, new BigDecimal("2.50"), new BigDecimal("1.00"), Date.valueOf("2027-06-30"), rackA);
        db.update("INSERT INTO medicine(name,batch_no,category,quantity,price,cost_price,expiry_date,rack_id) VALUES(?,?,?,?,?,?,?,?)",
          "Amoxicillin 250 mg", "SMP-AMX-02", "Capsule", 60, new BigDecimal("8.00"), new BigDecimal("4.50"), Date.valueOf("2027-09-30"), rackA);
        db.update("INSERT INTO medicine(name,batch_no,category,quantity,price,cost_price,expiry_date,rack_id) VALUES(?,?,?,?,?,?,?,?)",
          "Cetirizine 10 mg", "SMP-CTZ-03", "Tablet", 85, new BigDecimal("3.00"), new BigDecimal("1.20"), Date.valueOf("2028-01-31"), rackB);
        db.update("INSERT INTO medicine(name,batch_no,category,quantity,price,cost_price,expiry_date,rack_id) VALUES(?,?,?,?,?,?,?,?)",
          "Cough Relief Syrup 100 ml", "SMP-CRS-04", "Syrup", 24, new BigDecimal("75.00"), new BigDecimal("48.00"), Date.valueOf("2027-04-30"), rackB);
      }
      db.update("UPDATE medicine SET cost_price=? WHERE batch_no='SMP-PCM-01' AND cost_price IS NULL", new BigDecimal("1.00"));
      db.update("UPDATE medicine SET cost_price=? WHERE batch_no='SMP-AMX-02' AND cost_price IS NULL", new BigDecimal("4.50"));
      db.update("UPDATE medicine SET cost_price=? WHERE batch_no='SMP-CTZ-03' AND cost_price IS NULL", new BigDecimal("1.20"));
      db.update("UPDATE medicine SET cost_price=? WHERE batch_no='SMP-CRS-04' AND cost_price IS NULL", new BigDecimal("48.00"));
    };
  }

  private static String hash(String value) {
    try {
      byte[] salt = "MedInventoryDemoSalt".getBytes(StandardCharsets.UTF_8);
      byte[] data = (value + Base64.getEncoder().encodeToString(salt)).getBytes(StandardCharsets.UTF_8);
      for (int i=0;i<12000;i++) data = MessageDigest.getInstance("SHA-256").digest(data);
      return Base64.getEncoder().encodeToString(data);
    } catch (Exception e) { throw new RuntimeException(e); }
  }
  private Map<String,Object> current(HttpSession s) {
    Object u=s.getAttribute("user");
    if (u == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Please log in");
    return (Map<String,Object>)u;
  }
  private boolean owner(HttpSession s) { return "OWNER".equals(current(s).get("role")); }
  private void requireEither(HttpSession s, String first, String second) {
    Map<String,Object> u=current(s);
    if ("OWNER".equals(u.get("role"))) return;
    String p=String.valueOf(u.get("permission"));
    if (!p.equals("BOTH") && !p.equals(first) && !p.equals(second))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Your account does not have this permission");
  }
  private void require(HttpSession s, String permission) {
    Map<String,Object> u=current(s);
    if ("OWNER".equals(u.get("role"))) return;
    String p=String.valueOf(u.get("permission"));
    if (!p.equals("BOTH") && !p.equals(permission))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Your account does not have this permission");
  }
  private boolean canManageInventory(HttpSession s) {
    Map<String,Object> u=current(s);
    String permission=String.valueOf(u.get("permission"));
    return "OWNER".equals(u.get("role")) || "INVENTORY".equals(permission) || "BOTH".equals(permission);
  }
  private Timestamp startOf(LocalDate date) { return Timestamp.valueOf(date.atStartOfDay()); }
  private Map<String,Object> salesWindow(LocalDate start,LocalDate end,Long userId) {
    String sql="SELECT COUNT(*) AS bill_count,COALESCE(SUM(total),0) AS sales FROM bill WHERE created_at>=? AND created_at<?";
    List<Object> args=new ArrayList<>(List.of(startOf(start),startOf(end)));
    if(userId!=null) {
      sql="SELECT COUNT(*) AS bill_count,COALESCE(SUM(total),0) AS sales FROM bill WHERE created_by=? AND created_at>=? AND created_at<?";
      args.add(0,userId);
    }
    return db.queryForMap(sql,args.toArray());
  }
  private Map<String,Object> salesPeriods(Long userId) {
    LocalDate today=LocalDate.now(), tomorrow=today.plusDays(1);
    LocalDate week=today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    LocalDate month=today.withDayOfMonth(1);
    Map<String,Object> periods=new LinkedHashMap<>();
    periods.put("day",salesWindow(today,tomorrow,userId));
    periods.put("week",salesWindow(week,week.plusWeeks(1),userId));
    periods.put("month",salesWindow(month,month.plusMonths(1),userId));
    return periods;
  }
  private void recordStockNotification(String medicineName,int quantity,HttpSession s) {
    if(quantity<=0) return;
    long userId=((Number)current(s).get("id")).longValue();
    db.update("INSERT INTO stock_notification(medicine_name,quantity_added,created_by) VALUES(?,?,?)",medicineName,quantity,userId);
  }
  @PostMapping("/login") public Map<String,Object> login(@RequestBody Map<String,String> body,HttpSession session) {
    List<Map<String,Object>> rows=db.queryForList("SELECT * FROM app_user WHERE username=?",body.getOrDefault("username",""));
    if(rows.isEmpty() || !hash(body.getOrDefault("password","")).equals(rows.get(0).get("PASSWORD_HASH")))
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Invalid username or password");
    Map<String,Object> r=rows.get(0), user=new HashMap<>();
    user.put("id",r.get("ID")); user.put("username",r.get("USERNAME")); user.put("name",r.get("DISPLAY_NAME"));
    user.put("role",r.get("ROLE")); user.put("permission",r.get("PERMISSION"));
    session.setAttribute("user",user); return user;
  }
  @GetMapping("/me") public Map<String,Object> me(HttpSession s){ return current(s); }
  @PostMapping("/logout") public Map<String,String> logout(HttpSession s){s.invalidate();return Map.of("message","Logged out");}

  @GetMapping("/summary") public Map<String,Object> summary(HttpSession s) {
    current(s);
    return Map.of("medicines",db.queryForObject("SELECT COUNT(*) FROM medicine",Integer.class),
      "lowStock",db.queryForObject("SELECT COUNT(*) FROM medicine WHERE quantity <= 10",Integer.class),
      "racks",db.queryForObject("SELECT COUNT(*) FROM rack",Integer.class),
      "bills",db.queryForObject("SELECT COUNT(*) FROM bill",Integer.class));
  }
  @GetMapping("/dashboard") public Map<String,Object> dashboard(HttpSession s) {
    Map<String,Object> user=current(s), result=new HashMap<>();
    long userId=((Number)user.get("id")).longValue();
    if ("OWNER".equals(user.get("role"))) {
      BigDecimal sales=db.queryForObject("SELECT COALESCE(SUM(total),0) FROM bill",BigDecimal.class);
      BigDecimal expenses=db.queryForObject("SELECT COALESCE(SUM(amount),0) FROM expense",BigDecimal.class);
      BigDecimal costOfGoods=db.queryForObject("SELECT COALESCE(SUM(unit_cost*quantity),0) FROM bill_item WHERE unit_cost IS NOT NULL",BigDecimal.class);
      Integer missingCostLines=db.queryForObject("SELECT COUNT(*) FROM bill_item WHERE unit_cost IS NULL",Integer.class);
      BigDecimal profitLoss=missingCostLines!=null && missingCostLines>0?null:sales.subtract(costOfGoods).subtract(expenses);
      result.put("role","OWNER");
      result.put("medicineCount",db.queryForObject("SELECT COUNT(*) FROM medicine",Integer.class));
      result.put("stockUnits",db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM medicine",Integer.class));
      result.put("lowStockCount",db.queryForObject("SELECT COUNT(*) FROM medicine WHERE quantity<=10",Integer.class));
      result.put("availableCategoryCount",db.queryForObject("SELECT COUNT(DISTINCT NULLIF(TRIM(category),'')) FROM medicine",Integer.class));
      result.put("expiredMedicineCount",db.queryForObject("SELECT COUNT(*) FROM medicine WHERE quantity>0 AND expiry_date<CURRENT_DATE",Integer.class));
      result.put("systemUserCount",db.queryForObject("SELECT COUNT(*) FROM app_user",Integer.class));
      result.put("rackCount",db.queryForObject("SELECT COUNT(*) FROM rack",Integer.class));
      result.put("billCount",db.queryForObject("SELECT COUNT(*) FROM bill",Integer.class));
      result.put("salesPeriods",salesPeriods(null));
      result.put("sales",sales);
      result.put("costOfGoods",costOfGoods);
      result.put("expenses",expenses);
      result.put("profitLoss",profitLoss);
      result.put("missingCostLines",missingCostLines);
      result.put("stockRetailValue",db.queryForObject("SELECT COALESCE(SUM(quantity*price),0) FROM medicine",BigDecimal.class));
      result.put("stockCostValue",db.queryForObject("SELECT COALESCE(SUM(quantity*cost_price),0) FROM medicine WHERE cost_price IS NOT NULL",BigDecimal.class));
      result.put("medicinesMissingCost",db.queryForObject("SELECT COUNT(*) FROM medicine WHERE cost_price IS NULL",Integer.class));
      result.put("lowStockMedicines",db.queryForList("SELECT m.id,m.name,m.quantity,m.price,m.expiry_date,r.rack_name,r.row_name,r.shelf_name FROM medicine m LEFT JOIN rack r ON m.rack_id=r.id WHERE m.quantity<=10 ORDER BY m.quantity,m.name"));
      result.put("expiringMedicines",db.queryForList("SELECT m.id,m.name,m.quantity,m.expiry_date,r.rack_name,r.row_name,r.shelf_name FROM medicine m LEFT JOIN rack r ON m.rack_id=r.id WHERE m.quantity>0 AND m.expiry_date IS NOT NULL AND m.expiry_date<=? ORDER BY m.expiry_date,m.name",
        Date.valueOf(LocalDate.now().plusDays(90))));
      LocalDate today=LocalDate.now(), week=today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), month=today.withDayOfMonth(1);
      result.put("salesByWorker",db.queryForList("SELECT b.created_by AS user_id,COALESCE(u.display_name,'Unattributed') AS employee,"+
        "COUNT(CASE WHEN b.created_at>=? AND b.created_at<? THEN 1 END) AS day_bills,COALESCE(SUM(CASE WHEN b.created_at>=? AND b.created_at<? THEN b.total ELSE 0 END),0) AS day_sales,"+
        "COUNT(CASE WHEN b.created_at>=? AND b.created_at<? THEN 1 END) AS week_bills,COALESCE(SUM(CASE WHEN b.created_at>=? AND b.created_at<? THEN b.total ELSE 0 END),0) AS week_sales,"+
        "COUNT(CASE WHEN b.created_at>=? AND b.created_at<? THEN 1 END) AS month_bills,COALESCE(SUM(CASE WHEN b.created_at>=? AND b.created_at<? THEN b.total ELSE 0 END),0) AS month_sales "+
        "FROM app_user u LEFT JOIN bill b ON b.created_by=u.id WHERE u.role='WORKER' GROUP BY u.id,u.display_name ORDER BY month_sales DESC",
        startOf(today),startOf(today.plusDays(1)),startOf(today),startOf(today.plusDays(1)),
        startOf(week),startOf(week.plusWeeks(1)),startOf(week),startOf(week.plusWeeks(1)),
        startOf(month),startOf(month.plusMonths(1)),startOf(month),startOf(month.plusMonths(1))));
      result.put("recentBills",db.queryForList("SELECT b.id,b.customer_name,b.total,b.created_at,COALESCE(u.display_name,'Unattributed') AS employee FROM bill b LEFT JOIN app_user u ON b.created_by=u.id ORDER BY b.created_at DESC LIMIT 10"));
      result.put("recentExpenses",db.queryForList("SELECT id,description,amount,expense_date FROM expense ORDER BY expense_date DESC,created_at DESC LIMIT 10"));
      LocalDate chartStart=today.minusDays(6);
      result.put("categoryStock",db.queryForList("SELECT COALESCE(NULLIF(category,''),'Uncategorised') AS category,COALESCE(SUM(quantity),0) AS units FROM medicine GROUP BY COALESCE(NULLIF(category,''),'Uncategorised') ORDER BY units DESC"));
      result.put("dailySales",db.queryForList("SELECT CAST(created_at AS DATE) AS sale_date,COALESCE(SUM(total),0) AS sales,COUNT(*) AS bills FROM bill WHERE created_at>=? AND created_at<? GROUP BY CAST(created_at AS DATE) ORDER BY sale_date",
        startOf(chartStart),startOf(today.plusDays(1))));
      result.put("unreadStockNotifications",db.queryForObject("SELECT COUNT(*) FROM stock_notification WHERE read_at IS NULL",Integer.class));
      result.put("stockNotifications",db.queryForList("SELECT n.id,n.medicine_name,n.quantity_added,n.created_at,n.read_at,COALESCE(u.display_name,'Unknown') AS actor FROM stock_notification n LEFT JOIN app_user u ON n.created_by=u.id ORDER BY n.created_at DESC LIMIT 20"));
      result.put("pendingLocationRequests",db.queryForList("SELECT q.id,q.rack_name,q.row_name,q.shelf_name,q.requested_at,u.display_name AS requested_by FROM rack_request q JOIN app_user u ON q.requested_by=u.id WHERE q.status='PENDING' ORDER BY q.requested_at"));
    } else {
      result.put("role","WORKER");
      result.put("billCount",db.queryForObject("SELECT COUNT(*) FROM bill WHERE created_by=?",Integer.class,userId));
      result.put("sales",db.queryForObject("SELECT COALESCE(SUM(total),0) FROM bill WHERE created_by=?",BigDecimal.class,userId));
      result.put("salesPeriods",salesPeriods(userId));
      result.put("recentBills",db.queryForList("SELECT id,customer_name,total,created_at FROM bill WHERE created_by=? ORDER BY created_at DESC LIMIT 10",userId));
    }
    return result;
  }
  @GetMapping("/medicines") public List<Map<String,Object>> medicines(HttpSession s) {
    requireEither(s,"BILLING","INVENTORY");
    String costColumn=canManageInventory(s)?"m.cost_price,":"";
    return db.queryForList("SELECT m.id,m.name,m.batch_no,m.category,m.quantity,m.price,"+costColumn+"m.expiry_date,m.rack_id,r.rack_name,r.row_name,r.shelf_name FROM medicine m LEFT JOIN rack r ON m.rack_id=r.id ORDER BY m.name");
  }
  @PostMapping("/medicines") public Map<String,Object> addMedicine(@RequestBody Map<String,Object> b,HttpSession s) {
    require(s,"INVENTORY");
    int quantity=Integer.parseInt(String.valueOf(b.getOrDefault("quantity",0)));
    String name=String.valueOf(b.get("name"));
    db.update("INSERT INTO medicine(name,batch_no,category,quantity,price,cost_price,expiry_date,rack_id) VALUES(?,?,?,?,?,?,?,?)",
      name,b.get("batchNo"),b.get("category"),quantity,
      new BigDecimal(String.valueOf(b.getOrDefault("price","0"))),
      requiredDecimal(b.get("costPrice"),"Purchase cost"),
      (b.get("expiryDate")==null || b.get("expiryDate").toString().isBlank())?null:Date.valueOf(b.get("expiryDate").toString()),
      (b.get("rackId")==null || b.get("rackId").toString().isBlank())?null:Long.valueOf(b.get("rackId").toString()));
    recordStockNotification(name,quantity,s);
    return Map.of("message","Medicine added");
  }
  @PutMapping("/medicines/{id}") public Map<String,String> updateMedicine(@PathVariable long id,@RequestBody Map<String,Object>b,HttpSession s) {
    require(s,"INVENTORY");
    Integer previousQuantity=db.queryForObject("SELECT quantity FROM medicine WHERE id=?",Integer.class,id);
    int quantity=Integer.parseInt(String.valueOf(b.getOrDefault("quantity",0)));
    db.update("UPDATE medicine SET name=?,batch_no=?,category=?,quantity=?,price=?,cost_price=?,expiry_date=?,rack_id=? WHERE id=?",
      b.get("name"),b.get("batchNo"),b.get("category"),Integer.parseInt(String.valueOf(b.getOrDefault("quantity",0))),
      new BigDecimal(String.valueOf(b.getOrDefault("price","0"))),
      requiredDecimal(b.get("costPrice"),"Purchase cost"),
      (b.get("expiryDate")==null || b.get("expiryDate").toString().isBlank())?null:Date.valueOf(b.get("expiryDate").toString()),
      (b.get("rackId")==null || b.get("rackId").toString().isBlank())?null:Long.valueOf(b.get("rackId").toString()),id);
    if(previousQuantity!=null && quantity>previousQuantity) recordStockNotification(String.valueOf(b.get("name")),quantity-previousQuantity,s);
    return Map.of("message","Medicine updated");
  }
  private BigDecimal optionalDecimal(Object value) {
    if (value==null || value.toString().isBlank()) return null;
    try { return new BigDecimal(value.toString()); }
    catch (NumberFormatException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Purchase cost must be a valid amount"); }
  }
  private BigDecimal requiredDecimal(Object value,String label) {
    BigDecimal amount=optionalDecimal(value);
    if(amount==null || amount.signum()<0)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,label+" must be zero or greater");
    return amount;
  }
  @DeleteMapping("/medicines/{id}") public Map<String,String> deleteMedicine(@PathVariable long id,HttpSession s) {
    require(s,"INVENTORY"); db.update("DELETE FROM medicine WHERE id=?",id); return Map.of("message","Medicine deleted");
  }
  @GetMapping("/racks") public List<Map<String,Object>> racks(HttpSession s){requireEither(s,"BILLING","INVENTORY");return db.queryForList("SELECT * FROM rack ORDER BY rack_name");}
  @PostMapping("/racks") public Map<String,String> addRack(@RequestBody Map<String,String>b,HttpSession s) {
    String rackName=b.getOrDefault("rackName","").trim();
    if(rackName.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter a rack name");
    if(owner(s)) {
      db.update("INSERT INTO rack(rack_name,row_name,shelf_name) VALUES(?,?,?)",rackName,b.get("rowName"),b.get("shelfName"));
      return Map.of("message","Rack created");
    }
    require(s,"INVENTORY");
    long userId=((Number)current(s).get("id")).longValue();
    db.update("INSERT INTO rack_request(rack_name,row_name,shelf_name,requested_by) VALUES(?,?,?,?)",rackName,b.get("rowName"),b.get("shelfName"),userId);
    return Map.of("message","Location request sent to the owner for approval");
  }
  @GetMapping("/rack-requests") public List<Map<String,Object>> rackRequests(HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    return db.queryForList("SELECT q.id,q.rack_name,q.row_name,q.shelf_name,q.requested_at,u.display_name AS requested_by FROM rack_request q JOIN app_user u ON q.requested_by=u.id WHERE q.status='PENDING' ORDER BY q.requested_at");
  }
  @GetMapping("/my-rack-requests") public List<Map<String,Object>> myRackRequests(HttpSession s) {
    require(s,"INVENTORY");
    long userId=((Number)current(s).get("id")).longValue();
    return db.queryForList("SELECT id,rack_name,row_name,shelf_name,status,requested_at,reviewed_at FROM rack_request WHERE requested_by=? ORDER BY requested_at DESC LIMIT 20",userId);
  }
  @Transactional
  @PostMapping("/rack-requests/{id}/approve") public Map<String,String> approveRackRequest(@PathVariable long id,HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    Map<String,Object> request=db.queryForMap("SELECT * FROM rack_request WHERE id=?",id);
    if(!"PENDING".equals(request.get("STATUS"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"This location request has already been reviewed");
    db.update("INSERT INTO rack(rack_name,row_name,shelf_name) VALUES(?,?,?)",request.get("RACK_NAME"),request.get("ROW_NAME"),request.get("SHELF_NAME"));
    long reviewer=((Number)current(s).get("id")).longValue();
    db.update("UPDATE rack_request SET status='APPROVED',reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP WHERE id=?",reviewer,id);
    return Map.of("message","Location request approved");
  }
  @PostMapping("/rack-requests/{id}/reject") public Map<String,String> rejectRackRequest(@PathVariable long id,HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    long reviewer=((Number)current(s).get("id")).longValue();
    int updated=db.update("UPDATE rack_request SET status='REJECTED',reviewed_by=?,reviewed_at=CURRENT_TIMESTAMP WHERE id=? AND status='PENDING'",reviewer,id);
    if(updated==0) throw new ResponseStatusException(HttpStatus.CONFLICT,"This location request has already been reviewed");
    return Map.of("message","Location request rejected");
  }
  @PostMapping("/notifications/read") public Map<String,String> markNotificationsRead(HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    db.update("UPDATE stock_notification SET read_at=CURRENT_TIMESTAMP WHERE read_at IS NULL");
    return Map.of("message","Stock notifications marked as read");
  }
  @DeleteMapping("/racks/{id}") public Map<String,String> deleteRack(@PathVariable long id,HttpSession s) {
    require(s,"INVENTORY"); db.update("UPDATE medicine SET rack_id=NULL WHERE rack_id=?",id); db.update("DELETE FROM rack WHERE id=?",id); return Map.of("message","Rack deleted");
  }
  @GetMapping("/workers") public List<Map<String,Object>> workers(HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    return db.queryForList("SELECT id,username,display_name,permission FROM app_user WHERE role='WORKER' ORDER BY id DESC");
  }
  @PostMapping("/workers") public Map<String,String> createWorker(@RequestBody Map<String,String>b,HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    String permission=b.getOrDefault("permission","BILLING");
    if(!List.of("BILLING","INVENTORY","BOTH").contains(permission)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid permission");
    db.update("INSERT INTO app_user(username,password_hash,display_name,role,permission) VALUES(?,?,?,?,?)",
      b.get("username"),hash(b.get("password")),b.getOrDefault("name",b.get("username")),"WORKER",permission);
    return Map.of("message","Worker account created");
  }
  @Transactional
  @PostMapping("/bills") public Map<String,Object> createBill(@RequestBody Map<String,Object>b,HttpSession s) {
    require(s,"BILLING");
    List<Map<String,Object>> items=(List<Map<String,Object>>)b.get("items");
    if(items==null || items.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Add at least one item");
    BigDecimal total=BigDecimal.ZERO;
    Map<Long,Integer> requestedQuantities=new HashMap<>();
    for(Map<String,Object> item:items) {
      long id=Long.parseLong(String.valueOf(item.get("medicineId")));
      int qty=Integer.parseInt(String.valueOf(item.get("quantity")));
      if(qty<1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Quantity must be at least one");
      requestedQuantities.merge(id,qty,Integer::sum);
    }
    for(Map.Entry<Long,Integer> requested:requestedQuantities.entrySet()) {
      Map<String,Object> med=db.queryForMap("SELECT * FROM medicine WHERE id=?",requested.getKey());
      Object expiry=med.get("EXPIRY_DATE");
      if(expiry instanceof Date && ((Date)expiry).toLocalDate().isBefore(LocalDate.now()))
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,med.get("NAME")+" is expired and cannot be billed");
      int stock=((Number)med.get("QUANTITY")).intValue();
      if(requested.getValue()>stock) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Out of stock: only "+stock+" available for "+med.get("NAME"));
      BigDecimal price=(BigDecimal)med.get("PRICE");
      total=total.add(price.multiply(BigDecimal.valueOf(requested.getValue())));
    }
    long userId=((Number)current(s).get("id")).longValue();
    BigDecimal billTotal=total;
    KeyHolder keyHolder=new GeneratedKeyHolder();
    db.update(connection -> {
      var statement=connection.prepareStatement("INSERT INTO bill(customer_name,total,created_by) VALUES(?,?,?)",Statement.RETURN_GENERATED_KEYS);
      statement.setObject(1,b.getOrDefault("customerName","Walk-in customer"));
      statement.setBigDecimal(2,billTotal);
      statement.setLong(3,userId);
      return statement;
    },keyHolder);
    Long billId=Objects.requireNonNull(keyHolder.getKey()).longValue();
    for(Map<String,Object> item:items) {
      long id=Long.parseLong(String.valueOf(item.get("medicineId"))); int qty=Integer.parseInt(String.valueOf(item.get("quantity")));
      Map<String,Object> med=db.queryForMap("SELECT * FROM medicine WHERE id=?",id);
      BigDecimal price=(BigDecimal)med.get("PRICE"), line=price.multiply(BigDecimal.valueOf(qty));
      BigDecimal cost=(BigDecimal)med.get("COST_PRICE");
      db.update("INSERT INTO bill_item(bill_id,medicine_id,medicine_name,quantity,unit_price,line_total,unit_cost) VALUES(?,?,?,?,?,?,?)",
        billId,id,med.get("NAME"),qty,price,line,cost);
      db.update("UPDATE medicine SET quantity=quantity-? WHERE id=?",qty,id);
    }
    return Map.of("billId",billId,"total",total,"message","Bill saved and stock updated");
  }
  @GetMapping("/expenses") public List<Map<String,Object>> expenses(HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    return db.queryForList("SELECT id,description,amount,expense_date,created_at FROM expense ORDER BY expense_date DESC,created_at DESC");
  }
  @PostMapping("/expenses") public Map<String,String> addExpense(@RequestBody Map<String,Object> body,HttpSession s) {
    if(!owner(s)) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Owner only");
    String description=String.valueOf(body.getOrDefault("description","")).trim();
    if(description.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter an expense description");
    BigDecimal amount=optionalDecimal(body.get("amount"));
    if(amount==null || amount.signum()<=0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Expense amount must be greater than zero");
    Date expenseDate;
    try { expenseDate=body.get("expenseDate")==null || body.get("expenseDate").toString().isBlank()?new Date(System.currentTimeMillis()):Date.valueOf(body.get("expenseDate").toString()); }
    catch (IllegalArgumentException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Enter a valid expense date"); }
    long userId=((Number)current(s).get("id")).longValue();
    db.update("INSERT INTO expense(description,amount,expense_date,created_by) VALUES(?,?,?,?)",description,amount,expenseDate,userId);
    return Map.of("message","Expense recorded");
  }
  @GetMapping("/bills") public Map<String,Object> bills(
      @RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="25") int size,HttpSession s) {
    require(s,"BILLING");
    if(page<0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Page cannot be negative");
    int pageSize=Math.min(Math.max(size,1),100);
    long offset=(long)page*pageSize,userId=((Number)current(s).get("id")).longValue();
    boolean isOwner="OWNER".equals(current(s).get("role"));
    String filter=isOwner?"":" WHERE b.created_by=?";
    String query="SELECT b.id,b.customer_name,b.total,b.created_at,COALESCE(u.display_name,'Unattributed') AS employee FROM bill b LEFT JOIN app_user u ON b.created_by=u.id"+filter+" ORDER BY b.created_at DESC LIMIT ? OFFSET ?";
    List<Map<String,Object>> rows=isOwner
      ?db.queryForList(query,pageSize,offset)
      :db.queryForList(query,userId,pageSize,offset);
    Integer count=isOwner
      ?db.queryForObject("SELECT COUNT(*) FROM bill",Integer.class)
      :db.queryForObject("SELECT COUNT(*) FROM bill WHERE created_by=?",Integer.class,userId);
    return Map.of("bills",rows,"page",page,"size",pageSize,"total",count);
  }
  @ExceptionHandler(ResponseStatusException.class)
  public ResponseEntity<Map<String,String>> handleRequestError(ResponseStatusException e) {
    return ResponseEntity.status(e.getStatusCode()).body(Map.of("message",Objects.toString(e.getReason(),"Request failed")));
  }
}
