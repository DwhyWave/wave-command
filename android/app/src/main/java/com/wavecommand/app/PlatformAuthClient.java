package com.wavecommand.app;
import android.content.*;
import android.net.Uri;
import android.util.Base64;
import org.json.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.concurrent.*;
/** Official OAuth for YouTube/Instagram/Threads/Facebook.
 *  Password only on platform page. Tokens AES/GCM Keystore via SecretStore.
 *  App IDs + redirect + backend token-exchange URL come from oauth-config.json
 *  (empty until developer apps exist). App secrets never in APK: Meta code
 *  exchange goes to backend; YouTube uses PKCE without secret. */
final class PlatformAuthClient {
    interface Callback { void onResult(boolean ok, String message); }
    private final Context ctx; private final SecretStore secrets;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    PlatformAuthClient(Context c){ctx=c;secrets=new SecretStore(c);}
    private JSONObject config(){
        try(InputStream in=ctx.getAssets().open("oauth-config.json")){
            byte[] b=new byte[in.available()]; int n=in.read(b);
            return new JSONObject(new String(b,0,n,StandardCharsets.UTF_8));
        }catch(Exception e){return new JSONObject();}
    }
    private String cfg(String k){return config().optString(k,"").trim();}
    private String appId(String p){
        switch(p){case "youtube":return cfg("youtubeClientId");
            case "instagram":return cfg("instagramAppId");
            case "threads":return cfg("threadsAppId");
            case "facebook":return cfg("facebookAppId");default:return "";}
    }
    private String scope(String p){
        switch(p){
            case "youtube":return "https://www.googleapis.com/auth/youtube.upload https://www.googleapis.com/auth/youtube.readonly";
            case "instagram":return "instagram_business_basic,instagram_business_content_publish";
            case "threads":return "threads_basic,threads_content_publish";
            case "facebook":return "pages_show_list,pages_read_engagement,pages_manage_posts";
            default:return "";}
    }
    private String authBase(String p){
        switch(p){
            case "youtube":return "https://accounts.google.com/o/oauth2/v2/auth";
            case "instagram":return "https://www.instagram.com/oauth/authorize";
            case "threads":return "https://threads.com/oauth/authorize";
            case "facebook":return "https://www.facebook.com/v21.0/dialog/oauth";
            default:return "";}
    }
    private String redirect(String p){
        String r=cfg("redirectUri");
        return r.isEmpty()?"wavecommand://oauth/"+p:r;
    }
    boolean configured(String p){
        if(appId(p).isEmpty())return false;
        return "youtube".equals(p)||!cfg("tokenExchangeUrl").isEmpty();
    }
    String statusJson(){
        try{JSONObject o=new JSONObject();
            for(String p:new String[]{"youtube","instagram","threads","facebook"}){
                JSONObject s=new JSONObject();
                s.put("configured",configured(p));
                s.put("connected",secrets.has("oauth_"+p+"_token"));
                s.put("username",secrets.get("oauth_"+p+"_username")==null?"":secrets.get("oauth_"+p+"_username"));
                o.put(p,s);
            }return o.toString();
        }catch(Exception e){return "{}";}
    }
    /** Returns error message, or null after opening official login page. */
    String startLogin(String p){
        if(appId(p).isEmpty())return "Aplikasi developer "+p+" belum dibuat, login belum bisa dibuka.";
        if(!"youtube".equals(p)&&cfg("tokenExchangeUrl").isEmpty())
            return "Backend penukar token belum diatur, login "+p+" belum bisa dibuka.";
        try{
            String state=random(); secrets.put("oauth_"+p+"_state",state);
            Uri.Builder u=Uri.parse(authBase(p)).buildUpon()
                .appendQueryParameter("client_id",appId(p))
                .appendQueryParameter("redirect_uri",redirect(p))
                .appendQueryParameter("response_type","code")
                .appendQueryParameter("scope",scope(p))
                .appendQueryParameter("state",state);
            if("youtube".equals(p)){
                String verifier=random()+random();
                secrets.put("oauth_youtube_verifier",verifier);
                u.appendQueryParameter("code_challenge",challenge(verifier))
                 .appendQueryParameter("code_challenge_method","S256")
                 .appendQueryParameter("access_type","offline")
                 .appendQueryParameter("prompt","consent");
            }
            Intent i=new Intent(Intent.ACTION_VIEW,u.build());
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i); return null;
        }catch(Exception e){return "Login gagal dibuka: "+e.getMessage();}
    }
    void handleRedirect(Uri uri,Callback cb){
        String p=uri.getLastPathSegment();
        String code=uri.getQueryParameter("code"),state=uri.getQueryParameter("state");
        if(p==null||code==null){cb.onResult(false,"Login dibatalkan.");return;}
        if(state==null||!state.equals(secrets.get("oauth_"+p+"_state"))){
            cb.onResult(false,"Login ditolak: state tidak cocok.");return;}
        io.execute(()->{
            try{
                JSONObject r;
                if("youtube".equals(p)){
                    String body="code="+enc(code)+"&client_id="+enc(appId(p))
                        +"&redirect_uri="+enc(redirect(p))+"&grant_type=authorization_code"
                        +"&code_verifier="+enc(secrets.get("oauth_youtube_verifier"));
                    r=post("https://oauth2.googleapis.com/token",body);
                }else{
                    JSONObject req=new JSONObject();
                    req.put("platform",p);req.put("code",code);req.put("redirect_uri",redirect(p));
                    r=postJson(cfg("tokenExchangeUrl"),req.toString());
                }
                String token=r.optString("access_token","");
                if(token.isEmpty())throw new Exception("token kosong");
                secrets.put("oauth_"+p+"_token",token);
                if(!r.optString("refresh_token","").isEmpty())
                    secrets.put("oauth_"+p+"_refresh",r.optString("refresh_token"));
                String user=r.optString("username","");
                if(user.isEmpty()&&"youtube".equals(p))user=youtubeHandle(token);
                secrets.put("oauth_"+p+"_username",user);
                cb.onResult(true,"Terhubung"+(user.isEmpty()?"":" sebagai "+user));
            }catch(Exception e){cb.onResult(false,"Login "+p+" gagal: "+e.getMessage());}
        });
    }
    void logout(String p){
        secrets.remove("oauth_"+p+"_token");secrets.remove("oauth_"+p+"_refresh");
        secrets.remove("oauth_"+p+"_username");secrets.remove("oauth_"+p+"_state");
    }
    private String youtubeHandle(String token){
        try{
            HttpURLConnection c=(HttpURLConnection)new URL(
              "https://www.googleapis.com/youtube/v3/channels?part=snippet&mine=true").openConnection();
            c.setRequestProperty("Authorization","Bearer "+token);
            JSONObject r=new JSONObject(read(c));
            return r.getJSONArray("items").getJSONObject(0).getJSONObject("snippet").optString("customUrl","");
        }catch(Exception e){return "";}
    }
    private JSONObject post(String url,String body)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST");c.setDoOutput(true);
        c.setRequestProperty("Content-Type","application/x-www-form-urlencoded");
        c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        return new JSONObject(read(c));
    }
    private JSONObject postJson(String url,String body)throws Exception{
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST");c.setDoOutput(true);
        c.setRequestProperty("Content-Type","application/json");
        c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
        return new JSONObject(read(c));
    }
    private String read(HttpURLConnection c)throws Exception{
        c.setConnectTimeout(10000);c.setReadTimeout(15000);
        InputStream in=c.getResponseCode()<400?c.getInputStream():c.getErrorStream();
        try(BufferedReader r=new BufferedReader(new InputStreamReader(in,StandardCharsets.UTF_8))){
            StringBuilder b=new StringBuilder();String l;while((l=r.readLine())!=null)b.append(l);
            if(c.getResponseCode()>=400)throw new Exception("HTTP "+c.getResponseCode());
            return b.toString();
        }
    }
    private String random(){
        byte[] b=new byte[24];new SecureRandom().nextBytes(b);
        return Base64.encodeToString(b,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
    }
    private String challenge(String v)throws Exception{
        byte[] d=MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(d,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
    }
    private String enc(String s)throws Exception{
        return URLEncoder.encode(s==null?"":s,"UTF-8");
    }
}
