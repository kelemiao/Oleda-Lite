package cn.oleda.find;
import java.lang.reflect.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class FastArrivalInviteOrderTest {
 @Test void identicalBotInviteIsAcceptedOnceInEachNewOrder() throws Exception {
  Field rid=field("lastSeenRequestId"),hash=field("lastAutoAcceptedTpaHash");
  Object previousId=rid.get(null),previousHash=hash.get(null);
  Method claim=FastArrivalClient.class.getDeclaredMethod("claimOrdinaryInvite",String.class,String.class);
  claim.setAccessible(true);
  try {
   hash.set(null, "");rid.set(null,"order-1");
   String invite="[TSL] OlelaNK3 请求你传送到他的位置。(60 秒内有效)";
   assertTrue((boolean)claim.invoke(null,invite,"OlelaNK3"));
   assertFalse((boolean)claim.invoke(null,invite,"OlelaNK3"));
   rid.set(null,"order-2");
   assertTrue((boolean)claim.invoke(null,invite,"OlelaNK3"),"a new order must accept the same bot again");
  } finally {rid.set(null,previousId);hash.set(null,previousHash);}
 }
 private static Field field(String name) throws Exception {var f=FastArrivalClient.class.getDeclaredField(name);f.setAccessible(true);return f;}
}
