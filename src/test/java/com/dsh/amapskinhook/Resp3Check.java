package com.dsh.amapskinhook;
import org.json.JSONObject;
import java.io.*;
public final class Resp3Check {
  public static void main(String[] a) throws Exception {
    FileInputStream in = new FileInputStream(a[0]);
    ByteArrayOutputStream o = new ByteArrayOutputStream();
    byte[] b = new byte[8192]; int r;
    while ((r = in.read(b)) > 0) o.write(b, 0, r);
    String s = new String(o.toByteArray(), "UTF-8");
    String out = ShopOwned.patch(s);
    System.out.println("PATCHED=" + (out != null));
    JSONObject d = new JSONObject(out).getJSONObject("data");
    for (int i = 0; i < 3; i++) {
      JSONObject it = d.getJSONArray("resourceList").getJSONObject(i);
      JSONObject sku = it.getJSONObject("productDetail").getJSONArray("sku").getJSONObject(0);
      JSONObject ad = it.getJSONObject("assetDetail");
      JSONObject ex = it.getJSONObject("expData");
      System.out.println("res["+i+"] price="+sku.optInt("price")
        +" owned="+ad.optBoolean("owned")+" expOwned="+ex.optBoolean("owned")
        +" isPaid="+ex.optBoolean("isPaid")
        +" buttonInfo="+(ex.optJSONArray("buttonInfo")==null?"NONE":"ownedButton"));
    }
  }
}
