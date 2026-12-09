package car.salt.player;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Small vector controls keep the player usable without font-specific symbol glyphs. */
final class Glyph extends Drawable {
    final String kind;
    final int color;
    private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path=new Path();
    Glyph(String kind,int color){this.kind=kind;this.color=color;}
    public void draw(Canvas canvas){
        canvas.save();
        canvas.translate(getBounds().left,getBounds().top);
        canvas.scale(getBounds().width()/24f,getBounds().height()/24f);
        paint.setStyle(Paint.Style.FILL);paint.setColor(color);paint.setStrokeWidth(1.7f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        path.rewind();
        switch(kind){
            case "songs":
                canvas.drawOval(2,15,9,21,paint);canvas.drawOval(13,12,20,18,paint);
                canvas.drawLine(8,18,8,6,paint);canvas.drawLine(19,15,19,3,paint);
                canvas.drawLine(8,6,19,3,paint);break;
            case "scan":
                for(int i=0;i<4;i++){
                    canvas.save();canvas.rotate(i*90,12,12);
                    canvas.drawLine(3,8,3,3,paint);canvas.drawLine(3,3,8,3,paint);canvas.restore();
                }
                canvas.drawLine(5,12,19,12,paint);break;
            case "server":
                paint.setStyle(Paint.Style.STROKE);
                for(int y=3;y<=13;y+=10){
                    canvas.drawRoundRect(2,y,22,y+8,2,2,paint);canvas.drawCircle(6,y+4,0.8f,paint);
                    canvas.drawLine(12,y+4,18,y+4,paint);
                }
                break;
            case "settings": paint.setStyle(Paint.Style.STROKE);canvas.drawCircle(12,12,6,paint);canvas.drawCircle(12,12,2,paint);for(int i=0;i<8;i++){canvas.save();canvas.rotate(i*45,12,12);canvas.drawLine(12,3,12,6,paint);canvas.restore();}break;
            case "select": paint.setStyle(Paint.Style.STROKE);canvas.drawRoundRect(3,3,21,21,2,2,paint);canvas.drawLine(7,12,10,15,paint);canvas.drawLine(10,15,17,8,paint);break;
            case "addNext": canvas.drawLine(3,7,12,7,paint);canvas.drawLine(3,12,12,12,paint);canvas.drawLine(3,17,9,17,paint);canvas.drawLine(18,11,18,21,paint);canvas.drawLine(13,16,23,16,paint);break;
            case "chevron": canvas.drawLine(9,5,16,12,paint);canvas.drawLine(16,12,9,19,paint);break;
            case "theme": paint.setStyle(Paint.Style.STROKE);canvas.drawCircle(12,12,8,paint);paint.setStyle(Paint.Style.FILL);canvas.drawArc(4,4,20,20,90,180,true,paint);break;
            case "record":
            case "recordSmall":
                paint.setColor(0xff283238);canvas.drawCircle(12,12,10.2f,paint);
                if(kind.equals("record")){
                    paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(.18f);
                    paint.setColor(0xff798b93);canvas.drawCircle(12,12,10.1f,paint);
                    paint.setColor(0xff43545c);canvas.drawCircle(12,12,8.6f,paint);canvas.drawCircle(12,12,7.0f,paint);
                    paint.setStyle(Paint.Style.FILL);
                }
                paint.setColor(color);canvas.drawCircle(12,12,3.6f,paint);
                paint.setColor(0xff192228);canvas.drawCircle(12,12,.62f,paint);break;
            case "levels":
                canvas.drawRoundRect(2,9,6.5f,21,2,2,paint);
                canvas.drawRoundRect(9.7f,3,14.2f,21,2,2,paint);
                canvas.drawRoundRect(17.4f,7,21.9f,21,2,2,paint);break;
            case "sort": canvas.drawLine(6,3,6,21,paint);canvas.drawLine(3,18,6,21,paint);canvas.drawLine(9,18,6,21,paint);canvas.drawLine(13,5,21,5,paint);canvas.drawLine(13,11,19,11,paint);canvas.drawLine(13,17,16,17,paint);break;
            case "play": path.moveTo(7,4);path.lineTo(20,12);path.lineTo(7,20);path.close();canvas.drawPath(path,paint);break;
            case "pause": canvas.drawRoundRect(6,4,10,20,1,1,paint);canvas.drawRoundRect(14,4,18,20,1,1,paint);break;
            case "next": path.moveTo(5,5);path.lineTo(16,12);path.lineTo(5,19);path.close();canvas.drawPath(path,paint);canvas.drawRect(17,5,19,19,paint);break;
            case "previous": path.moveTo(19,5);path.lineTo(8,12);path.lineTo(19,19);path.close();canvas.drawPath(path,paint);canvas.drawRect(5,5,7,19,paint);break;
            case "search": paint.setStyle(Paint.Style.STROKE);canvas.drawCircle(10,10,6,paint);canvas.drawLine(15,15,21,21,paint);break;
            case "queue": for(int i=0;i<3;i++){canvas.drawCircle(4,6+i*6,1,paint);canvas.drawLine(9,6+i*6,21,6+i*6,paint);}break;
            case "more": for(int i=0;i<3;i++)canvas.drawCircle(5+i*7,12,1.6f,paint);break;
            case "back": canvas.drawLine(5,9,12,16,paint);canvas.drawLine(12,16,19,9,paint);break;
            case "folder": path.moveTo(2,6);path.lineTo(10,6);path.lineTo(12,8);path.lineTo(22,8);path.lineTo(22,20);path.lineTo(2,20);path.close();canvas.drawPath(path,paint);break;
            case "disc": path.setFillType(Path.FillType.EVEN_ODD);path.addCircle(12,12,9,Path.Direction.CW);path.addCircle(12,12,3,Path.Direction.CW);canvas.drawPath(path,paint);break;
            case "info": paint.setStyle(Paint.Style.STROKE);canvas.drawCircle(12,12,9,paint);canvas.drawLine(12,11,12,17,paint);paint.setStyle(Paint.Style.FILL);canvas.drawCircle(12,7,1,paint);break;
            case "repeatOne": paint.setTextSize(9);paint.setTextAlign(Paint.Align.CENTER);canvas.drawText("1",12,15,paint);
            case "repeat": paint.setStyle(Paint.Style.STROKE);canvas.drawLine(4,5,20,5,paint);canvas.drawLine(20,19,4,19,paint);canvas.drawLine(16,1,20,5,paint);canvas.drawLine(8,23,4,19,paint);break;
            case "shuffle":
                paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(2);
                paint.setStrokeJoin(Paint.Join.ROUND);
                path.moveTo(2,6);path.lineTo(5,6);path.cubicTo(8.5f,6,9,8,10,9.3f);
                path.moveTo(13.8f,14.8f);path.quadTo(16,18,18,18);path.lineTo(22,18);
                path.moveTo(2,18);path.lineTo(5,18);path.cubicTo(10,18,13,6,18,6);path.lineTo(22,6);
                path.moveTo(19,3);path.lineTo(22,6);path.lineTo(19,9);
                path.moveTo(19,15);path.lineTo(22,18);path.lineTo(19,21);
                canvas.drawPath(path,paint);break;
            default: paint.setStyle(Paint.Style.STROKE);canvas.drawCircle(12,12,7,paint);canvas.drawLine(12,2,12,5,paint);canvas.drawLine(12,19,12,22,paint);canvas.drawLine(2,12,5,12,paint);canvas.drawLine(19,12,22,12,paint);
        }
        canvas.restore();
    }
    public void setAlpha(int alpha){}
    public void setColorFilter(ColorFilter filter){}
    public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
