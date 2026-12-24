package cn.oleda.find;
import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class ResourceImportTest {
 @TempDir Path config;
 @AfterEach void cleanup(){Waypoints.clearSession();}
 static JsonObject document(int x){return JsonParser.parseString("{\"points\":[{\"id\":\"p\",\"name\":\"point\",\"x\":"+x+",\"y\":12,\"z\":16,\"image\":\"png\"}]}").getAsJsonObject();}
 static byte[] image()throws Exception {var out=new ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2,2,java.awt.image.BufferedImage.TYPE_INT_ARGB),"png",out);return out.toByteArray();}
 static byte[] archive(String entry) throws Exception {
  var bytes=new ByteArrayOutputStream();try(var zip=new ZipOutputStream(bytes)){
   zip.putNextEntry(new ZipEntry("points.json"));zip.write(document(2).toString().getBytes(StandardCharsets.UTF_8));zip.closeEntry();
   zip.putNextEntry(new ZipEntry(entry));zip.write(image());zip.closeEntry();
  }return bytes.toByteArray();
 }
 static byte[] encrypt(byte[] plain)throws Exception {
  byte[] nonce=new byte[12];new SecureRandom().nextBytes(nonce);
  var cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(TestPackages.KEY,"AES"),new GCMParameterSpec(128,nonce));
  var out=new ByteArrayOutputStream();out.write(new byte[]{'X','F','G','1',1});out.write(nonce);out.write(cipher.doFinal(plain));return out.toByteArray();
 }
 static String hash(byte[] bytes)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
 @Test void metadataUpdatesDestinationWithoutChangingImageOrInvalidatingUnchangedLists()throws Exception {
  assertTrue(Waypoints.parseZip(archive("images/p.png")));
  byte[] image=Waypoints.image("p");assertTrue(Waypoints.applyMetadata(document(153)));
  assertSame(image,Waypoints.image("p"));assertEquals(153,Waypoints.destination("p").x());
  Object token=Waypoints.storeToken();assertTrue(Waypoints.applyMetadata(document(153)));assertSame(token,Waypoints.storeToken());
 }
 @Test void authenticatedImportPreservesNewerMetadataAndPersistsCompleteCache()throws Exception {
  Waypoints.applyMetadata(document(153));byte[] blob=encrypt(archive("images/p.png"));
  var checked=new ArrayList<Integer>();
  assertTrue(Waypoints.importResources(config,blob,TestPackages.KEY,14,hash(blob),()->true,checked::add));
  assertEquals(List.of(1),checked);
  assertEquals(153,Waypoints.destination("p").x());assertArrayEquals(image(),Waypoints.image("p"));
  assertArrayEquals(blob,Files.readAllBytes(Waypoints.packageFile(config)));assertEquals(14,Waypoints.readLocalVersion(config));
 }
 @Test void staleSessionWrongHashTamperedCipherAndUnsafeArchiveLeaveInstalledDataUntouched()throws Exception {
  Waypoints.applyMetadata(document(153));byte[] blob=encrypt(archive("images/p.png"));
  assertFalse(Waypoints.importResources(config,blob,TestPackages.KEY,14,"0".repeat(64),()->true));
  assertFalse(Waypoints.importResources(config,blob,TestPackages.KEY,14,hash(blob),()->false));
  blob[blob.length-1]^=1;final byte[] damaged=blob;
  assertThrows(Exception.class,()->Waypoints.importResources(config,damaged,TestPackages.KEY,14,hash(damaged),()->true));
  byte[] unsafe=encrypt(archive("../escape.png"));
  assertFalse(Waypoints.importResources(config,unsafe,TestPackages.KEY,14,hash(unsafe),()->true));
  assertFalse(Files.exists(Waypoints.packageFile(config)));assertEquals(153,Waypoints.destination("p").x());
 }
 @Test void cancellingAfterImageVerificationDoesNotPublishTheImport()throws Exception {
  byte[] blob=encrypt(archive("images/p.png"));
  var checked=new ArrayList<Integer>();
  assertFalse(Waypoints.importResources(config,blob,TestPackages.KEY,14,hash(blob),checked::isEmpty,checked::add));
  assertEquals(List.of(1),checked);
  assertFalse(Files.exists(Waypoints.packageFile(config)));
 }
 @Test void duplicateIdsAndNonFiniteCoordinatesCannotReplaceMetadata(){
  Waypoints.applyMetadata(document(153));JsonObject bad=document(1);bad.getAsJsonArray("points").add(bad.getAsJsonArray("points").get(0).deepCopy());
  assertFalse(Waypoints.applyMetadata(bad));bad=document(1);bad.getAsJsonArray("points").get(0).getAsJsonObject().addProperty("x","NaN");
  assertFalse(Waypoints.applyMetadata(bad));assertEquals(153,Waypoints.destination("p").x());
 }
}
