package demo;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication @RestController @RequestMapping("/api")
public class DiningApplication {
 private static final Map<String,List<String>> FIELDS=Map.of(
  "dish_categories",List.of("name","description"),
  "dishes",List.of("category_id","name","price","stock","description","status"),
  "dish_reviews",List.of("dish_id","user_name","rating","content"),
  "dining_news",List.of("title","category","content","publisher","published_on"),
  "feedback",List.of("user_name","content"),
  "favorites",List.of("target_kind","target_id","user_name"),
  "likes",List.of("target_kind","target_id","user_name"),
  "browsing_history",List.of("target_kind","target_id","user_name")
 );
 private final JdbcTemplate db;
 public DiningApplication(JdbcTemplate db){this.db=db;}
 public static void main(String[] args){SpringApplication.run(DiningApplication.class,args);}
 @GetMapping("/dining_orders") List<Map<String,Object>> orders(){return db.queryForList("SELECT * FROM dining_orders ORDER BY id DESC");}
 @GetMapping("/{module}") List<Map<String,Object>> list(@PathVariable String module){fields(module);return db.queryForList("SELECT * FROM "+module+" ORDER BY id DESC");}
 @PostMapping("/{module}") @ResponseStatus(HttpStatus.CREATED) @Transactional void create(@PathVariable String module,@RequestBody Map<String,Object> in){if(module.equals("dining_orders")){placeOrder(in);return;}List<String> cols=fields(module);List<Object> vals=new ArrayList<>();for(String c:cols)vals.add(validate(c,in.get(c)));verifyTarget(module,in);String marks=String.join(",",Collections.nCopies(cols.size(),"?"));db.update("INSERT INTO "+module+" ("+String.join(",",cols)+") VALUES ("+marks+")",vals.toArray());}
 @PutMapping("/{module}/{id}") void edit(@PathVariable String module,@PathVariable long id,@RequestBody Map<String,Object> in){if(module.equals("dining_orders")||module.equals("browsing_history"))throw error(HttpStatus.METHOD_NOT_ALLOWED,"订单及浏览记录保留历史");List<String> cols=fields(module);List<Object> vals=new ArrayList<>();for(String c:cols)vals.add(validate(c,in.get(c)));verifyTarget(module,in);vals.add(id);String set=String.join(",",cols.stream().map(c->c+"=?").toList());if(db.update("UPDATE "+module+" SET "+set+" WHERE id=?",vals.toArray())==0)throw error(HttpStatus.NOT_FOUND,"记录不存在");}
 @DeleteMapping("/{module}/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void delete(@PathVariable String module,@PathVariable long id){if(module.equals("dining_orders")||module.equals("browsing_history"))throw error(HttpStatus.METHOD_NOT_ALLOWED,"订单及浏览记录保留历史");fields(module);if(db.update("DELETE FROM "+module+" WHERE id=?",id)==0)throw error(HttpStatus.NOT_FOUND,"记录不存在");}
 @PostMapping("/dining_orders/{id}/status") @Transactional void status(@PathVariable long id,@RequestBody Map<String,String> input){String next=input.get("status");Map<String,Object> row;try{row=db.queryForMap("SELECT status,dish_id,quantity FROM dining_orders WHERE id=?",id);}catch(Exception e){throw error(HttpStatus.NOT_FOUND,"订单不存在");}String current=row.get("status").toString();boolean allowed=current.equals("pending")&&List.of("preparing","cancelled").contains(next)||current.equals("preparing")&&List.of("ready","cancelled").contains(next)||current.equals("ready")&&next.equals("completed");if(!allowed)throw error(HttpStatus.CONFLICT,"订单状态不能这样变更");if(db.update("UPDATE dining_orders SET status=? WHERE id=? AND status=?",next,id,current)==0)throw error(HttpStatus.CONFLICT,"订单状态已变化");if(next.equals("cancelled"))db.update("UPDATE dishes SET stock=stock+? WHERE id=?",row.get("quantity"),row.get("dish_id"));}
 private void placeOrder(Map<String,Object> in){long dish=identifier(in.get("dish_id"));int qty=integer(in.get("quantity"),1,1000);String user=text(in.get("user_name"),80),note=text(in.get("pickup_note"),200);Map<String,Object> item;try{item=db.queryForMap("SELECT price,stock,status FROM dishes WHERE id=?",dish);}catch(Exception e){throw error(HttpStatus.BAD_REQUEST,"菜品不存在");}if(!"active".equals(item.get("status")))throw error(HttpStatus.CONFLICT,"菜品当前不可点单");int changed=db.update("UPDATE dishes SET stock=stock-? WHERE id=? AND stock>=?",qty,dish,qty);if(changed==0)throw error(HttpStatus.CONFLICT,"菜品库存不足");BigDecimal price=(BigDecimal)item.get("price"),total=price.multiply(BigDecimal.valueOf(qty));db.update("INSERT INTO dining_orders(user_name,dish_id,quantity,unit_price,total_amount,pickup_note) VALUES(?,?,?,?,?,?)",user,dish,qty,price,total,note);}
 private void verifyTarget(String module,Map<String,Object> in){if(List.of("favorites","likes","browsing_history").contains(module)){String kind=String.valueOf(in.get("target_kind"));String table=switch(kind){case "dish"->"dishes";case "news"->"dining_news";default->throw error(HttpStatus.BAD_REQUEST,"内容类型无效");};if(db.queryForList("SELECT id FROM "+table+" WHERE id=?",identifier(in.get("target_id"))).isEmpty())throw error(HttpStatus.BAD_REQUEST,"目标内容不存在");}}
 private List<String> fields(String m){List<String> f=FIELDS.get(m);if(f==null)throw error(HttpStatus.NOT_FOUND,"模块不存在");return f;}
 private Object validate(String c,Object v){if(c.endsWith("_on"))return date(v);if(c.endsWith("_id"))return identifier(v);if(List.of("stock","rating").contains(c)){int n=integer(v,c.equals("rating")?1:0,c.equals("rating")?5:1000000);return n;}if(c.equals("price")){try{BigDecimal n=new BigDecimal(String.valueOf(v));if(n.signum()>=0&&n.scale()<=2)return n;}catch(NumberFormatException ignored){}throw error(HttpStatus.BAD_REQUEST,"价格须为非负金额且最多两位小数");}int max=switch(c){case "description"->1500;case "content"->2000;case "target_kind"->20;case "title"->150;default->120;};if(v instanceof String s&&!s.isBlank()&&s.strip().length()<=max)return s.strip();throw error(HttpStatus.BAD_REQUEST,"必填字段为空或长度超限");}
 private int integer(Object v,int min,int max){try{int n=Integer.parseInt(String.valueOf(v));if(n>=min&&n<=max)return n;}catch(NumberFormatException ignored){}throw error(HttpStatus.BAD_REQUEST,"请输入有效数量");}
 private long identifier(Object v){try{long n=Long.parseLong(String.valueOf(v));if(n>0)return n;}catch(NumberFormatException ignored){}throw error(HttpStatus.BAD_REQUEST,"请选择有效关联记录");}
 private String text(Object v,int max){if(v instanceof String s&&!s.isBlank()&&s.strip().length()<=max)return s.strip();throw error(HttpStatus.BAD_REQUEST,"必填字段为空或长度超限");}
 private LocalDate date(Object v){try{return LocalDate.parse(String.valueOf(v));}catch(DateTimeParseException e){throw error(HttpStatus.BAD_REQUEST,"日期格式无效");}}
 private ResponseStatusException error(HttpStatus s,String m){return new ResponseStatusException(s,m);}
 @ExceptionHandler(ResponseStatusException.class) ResponseEntity<Map<String,String>> problem(ResponseStatusException e){return ResponseEntity.status(e.getStatus()).body(Map.of("error",e.getReason()));}
 @ExceptionHandler(DataIntegrityViolationException.class) @ResponseStatus(HttpStatus.CONFLICT) Map<String,String> conflict(){return Map.of("error","关联记录无效或数据库约束不满足");}
}
