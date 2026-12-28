import com.autopaddle.Engine;
import java.io.*; import java.nio.*;
public class EngineTest {
  public static void main(String[] a) throws Exception {
    int w=Integer.parseInt(a[1]), h=Integer.parseInt(a[2]); double fps=Double.parseDouble(a[3]);
    DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(a[0]),1<<20));
    byte[] fr=new byte[w*h*4]; Engine e=new Engine(); int i=0;
    PrintWriter out=new PrintWriter("res.csv");
    long ns=0;
    while(true){ try{in.readFully(fr);}catch(EOFException x){break;}
      long s=System.nanoTime();
      Engine.Result r=e.process(ByteBuffer.wrap(fr),w,h,w*4,i/fps);
      ns+=System.nanoTime()-s;
      out.printf("%d,%.3f,%b,%b,%b,%.1f,%.1f,%.1f,%.1f,%.1f,%.1f,%b,%.1f,%.3f,%.0f,%.0f%n",i,i/fps,r.ballFound,r.paddleFound,r.gameOver,r.ballX,r.ballY,r.ballR,r.padX,r.padW,r.padTop,r.predicted,r.targetX,r.timeToHit,r.vx,r.vy);
      i++; }
    out.close(); System.out.println("frames "+i+" avg ms "+(ns/1e6/i)+" field "+e.left()+","+e.right()+","+e.top()+","+e.bottom());
  }
}
