import com.autopaddle.Engine;
import java.io.*; import java.nio.*;
public class DistTest {
  public static void main(String[] a) throws Exception {
    int w=360,h=640,skip=Integer.parseInt(a[1]); Engine.SLOPE_PRIOR_PX=Double.parseDouble(a[2]);
    DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(a[0]),1<<20));
    byte[] fr=new byte[w*h*4]; Engine e=new Engine(); int i=0;
    PrintWriter out=new PrintWriter("res.csv");
    while(true){ try{in.readFully(fr);}catch(EOFException x){break;}
      if(i%skip==0){ Engine.Result r=e.process(ByteBuffer.wrap(fr),w,h,w*4,i/29.99);
        out.printf("%d,%b,%.1f,%.1f%n",i,r.predicted,r.targetX,r.timeToHit);}
      else out.printf("%d,false,0,0%n",i);
      i++; }
    out.close();
  }
}
