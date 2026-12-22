package com.basa.bashframe;
import java.io.*; import java.util.*; import java.util.concurrent.*;
public class NetTest {
  static void ok(boolean b, String m){ System.out.println((b?"OK   ":"FAIL ")+m); if(!b) System.exit(1); }
  public static void main(String[] a) throws Exception {
    final Map<String,byte[]> keys=new ConcurrentHashMap<>(); final byte[] photo=Proto.random(20_000_000);
    final String[] seenCode={null,null}; final boolean[] answer={false};
    Server s=new Server(new Server.Backend(){
      public String phoneId(){return "p1";} public String phoneName(){return "Anelov S24 čćž";}
      public byte[] key(String t){return keys.get(t);}
      public boolean askPair(String t,String n,String c){seenCode[0]=c; return answer[0];}
      public void paired(String t,String n,byte[] k){keys.put(t,k);}
      public void seen(String t){}
      public InputStream open(String c) throws IOException {
        if(c.equals("img 1")) return new ByteArrayInputStream(photo);
        if(c.equals("bad")) return new InputStream(){int n; public int read() throws IOException{ if(n++>50000) throw new IOException(); return 1;}};
        return null; }
    }); s.start();
    String tv="0123456789abcdef";
    Client.Phone p=Client.hello("127.0.0.1",1000);
    ok(p!=null&&p.name.equals("Anelov S24 čćž"),"hello");
    byte[] fake=Proto.random(32);
    try{Client.get("127.0.0.1",tv,fake,"img 1"); ok(false,"neupareni odbijen");}catch(Client.Denied e){ok(true,"neupareni odbijen");}
    ok(Client.pair("127.0.0.1",tv,"TV",c->{})==null && keys.isEmpty(),"odbijeno uparivanje");
    answer[0]=true;
    byte[] k=Client.pair("127.0.0.1",tv,"Grundig",c->seenCode[1]=c);
    ok(k!=null&&seenCode[0].equals(seenCode[1])&&seenCode[0].length()==6,"uparivanje, isti kod "+seenCode[1]);
    try{Client.get("127.0.0.1",tv,fake,"img 1"); ok(false,"pogresan kljuc");}catch(Client.Denied e){ok(true,"pogresan kljuc odbijen");}
    long t=System.nanoTime(); byte[] g=Client.get("127.0.0.1",tv,k,"img 1");
    ok(Arrays.equals(g,photo),"20 MB identicno originalu, "+(System.nanoTime()-t)/1000000+" ms");
    try{Client.get("127.0.0.1",tv,k,"img 2"); ok(false,"x");}catch(Client.Missing e){ok(true,"nedozvoljena slika");}
    try{Client.get("127.0.0.1",tv,k,"bad"); ok(false,"prekid");}catch(Client.Missing|Client.Denied e){ok(false,"prekid");}catch(IOException e){ok(true,"prekid na pola otkriven");}
    ExecutorService ex=Executors.newFixedThreadPool(6); List<Future<byte[]>> f=new ArrayList<>();
    for(int i=0;i<6;i++) f.add(ex.submit(()->Client.get("127.0.0.1",tv,k,"img 1")));
    for(Future<byte[]> x:f) ok(Arrays.equals(x.get(),photo),"paralelno"); ex.shutdown();
    Client.Phone q=Client.find(null,"p1",true); System.out.println("pretraga mreze: "+(q==null?"nije nadjen (nema LAN adrese u ovom okruzenju?)":q.host));
    ok(!Server.local(java.net.InetAddress.getByName("8.8.8.8")),"javna adresa odbijena");
    ok(Client.probe("127.0.0.1").equals("ok"),"provjera: radi");
    s.stop(); Thread.sleep(300);
    ok(Client.probe("127.0.0.1").equals("off"),"provjera: ugaseno");
    byte[] ip={(byte)192,(byte)168,5,20};
    ok(Client.hosts(ip,24).size()==253&&Client.hosts(ip,24).get(0).equals("192.168.5.1"),"mreza /24");
    ok(Client.hosts(ip,22).size()==1021&&Client.hosts(ip,22).get(0).equals("192.168.4.1"),"mreza /22");
    System.exit(0);
  }
}
