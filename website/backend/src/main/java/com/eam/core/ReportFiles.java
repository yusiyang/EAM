package com.eam.core;

import com.eam.security.Access.CurrentUser;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Service
class ReportFiles {
    private final ReportSheets sheets;
    ReportFiles(ReportSheets sheets) { this.sheets=sheets; }
    record Tile(String type,String metric,String group,String title,String business,String severity,String color,boolean legend,int size) {}
    record Board(String name, List<String> roles, List<String> departments, List<Tile> tiles) {}
    static void check(boolean ok) { if(!ok) throw new ResponseStatusException(BAD_REQUEST,"请检查报表参数与接收范围"); }
    static void validate(Board b) {
        check(b!=null && b.name()!=null && !b.name().isBlank() && b.name().length()<=60 && b.tiles()!=null && !b.tiles().isEmpty() && b.tiles().size()<=20);
        for(var tile:b.tiles()) {
            check(!"graph".equals(tile.type())||"assets".equals(tile.metric()));
            check(Set.of("bar","line","pie","ring","heat","graph","kpi","table").contains(tile.type()) && ReportSheets.TYPES.contains(tile.metric())
                && Set.of("business","category","month").contains(tile.group()) && tile.color().matches("#[a-fA-F0-9]{6}") && tile.size()>=14 && tile.size()<=32
                && tile.title().length()<=50 && tile.business().length()<=160 && tile.severity().length()<=12);
        }
    }
    static String quote(String value) {
        var clean=value.replaceAll("[\\p{Cntrl}]"," ");
        if(clean.matches("^[\\s\\p{Z}\\p{Cf}]*[=+@＝＋＠－-].*")) clean="'"+clean;
        return "\""+clean.replace("\"","\"\"")+"\"";
    }
    static byte[] encode(ReportSheets.Sheet sheet,String format) throws IOException {
        var lines=new ArrayList<List<String>>(); lines.add(sheet.columns()); lines.addAll(sheet.rows());
        if(format.equals("csv")) {
            var text=new StringBuilder("\uFEFF");
            for(var line:lines) text.append(String.join(",",line.stream().map(ReportFiles::quote).toList())).append("\r\n");
            return text.toString().getBytes(StandardCharsets.UTF_8);
        }
        check(format.equals("xlsx"));
        try(var book=new XSSFWorkbook(); var bytes=new ByteArrayOutputStream()) {
            var page=book.createSheet("架构治理报表"); page.createFreezePane(1,1); page.setDefaultColumnWidth(24);
            int i=0;
            for(var line:lines) {
                var row=page.createRow(i++); int j=0;
                for(String v:line) row.createCell(j++).setCellValue(v);
            }
            book.write(bytes); return bytes.toByteArray();
        }
    }
    record Point(String name,double value) {}
    static List<Point> points(Tile tile,ReportSheets.Sheet sheet) {
        var groups=new LinkedHashMap<String,double[]>();
        var columns=sheet.columns(); String metric=tile.metric();
        int category=switch(metric) {
            case "assets","health","risks","legacy","compliance" -> metric.equals("assets")?3:metric.equals("health")?3:4;
            case "projects" -> 3;
            case "performance","interfaces" -> 0;
            case "inventory" -> 4;
            default -> 2;
        };
        int date=-1;
        for(int i=0;i<columns.size();i++) if(columns.get(i).endsWith("日")||columns.get(i).equals("月份")||columns.get(i).equals("开始")) date=i;
        for(var row:sheet.rows()) {
            String key=tile.group().equals("business")?row.get(1):tile.group().equals("month")&&date>=0?row.get(date).substring(0,7):row.get(category);
            if(tile.type().equals("kpi")) key="合计";
            if(metric.equals("costs")) key+=" "+row.get(4);
            double value=switch(metric) {
                case "health" -> Double.parseDouble(row.get(2));
                case "monthly","costs" -> Double.parseDouble(row.get(3));
                case "compliance","legacy" -> row.get(5).equals("CLOSED")?100:0;
                case "local" -> switch(row.get(2)) {case "已适配","适配","是","true","ADAPTED","COMPATIBLE" -> 100; case "未适配","否","false","不适配","INCOMPATIBLE" -> 0; default -> Double.NaN;};
                default -> 1;
            };
            if(!Double.isFinite(value)) continue;
            var pair=groups.computeIfAbsent(key,k->new double[2]); pair[0]+=value; pair[1]++;
        }
        var points=new ArrayList<Point>();
        groups.forEach((key,p)->points.add(new Point(key,switch(metric) {
            case "health","local","compliance","legacy" -> p[0]/p[1];
            case "risks" -> p[0]*100/sheet.rows().size();
            default -> p[0];
        })));
        if(tile.group().equals("month")) points.sort(Comparator.comparing(Point::name));
        else points.sort(Comparator.comparingDouble(Point::value).reversed());
        return points;
    }
    static String shortText(String s,int n) { return s.length()>n?s.substring(0,n-1)+"…":s; }
    static String number(double v) { return java.math.BigDecimal.valueOf(v).setScale(2,java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString(); }
    static void network(Graphics2D g,Tile tile,ReportSheets.Network network) {
        if(network.nodes().isEmpty()){g.drawString("当前范围无基线关联",260,184);return;}
        var positions=new LinkedHashMap<String,java.awt.Point>();int i=0;
        for(var id:network.nodes().keySet()) {
            double angle=2*Math.PI*i++/network.nodes().size();
            positions.put(id,new java.awt.Point(350+(int)(238*Math.cos(angle)),198+(int)(106*Math.sin(angle))));
        }
        g.setColor(new Color(0xa7acbc));g.setStroke(new BasicStroke(2));
        for(var edge:network.edges()) {
            var a=positions.get(edge.sourceId());var b=positions.get(edge.targetId());g.drawLine(a.x,a.y,b.x,b.y);
        }
        positions.forEach((id,p)->{
            g.setColor(Color.decode(tile.color()));g.fillOval(p.x-10,p.y-10,20,20);
            if(tile.legend()) {
                String title=shortText(network.nodes().get(id),9);int w=g.getFontMetrics().stringWidth(title);
                g.setColor(Color.WHITE);g.fillRect(p.x-w/2,p.y-32,w,20);g.setColor(Color.DARK_GRAY);g.drawString(title,p.x-w/2,p.y-15);
            }
        });
    }
    void paint(Graphics2D g,Tile t,ReportSheets.Sheet sheet,CurrentUser actor) {
        var accent=Color.decode(t.color()); var ink=new Color(0x303744);
        g.setColor(Color.WHITE); g.fillRoundRect(6,6,708,348,18,18);
        g.setColor(ink); g.setFont(new Font("SansSerif",Font.BOLD,t.size())); g.drawString(shortText(t.title(),19),26,46);
        g.setFont(new Font("SansSerif",Font.PLAIN,17));
        if(t.type().equals("graph")){network(g,t,sheets.network(actor,sheet));return;}
        if(t.type().equals("table")&&!sheet.rows().isEmpty()) {
            int n=Math.min(4,sheet.columns().size());
            for(int col=0;col<n;col++) {
                int x=26+col*668/n;g.setColor(accent);g.drawString(sheet.columns().get(col),x,82);
                g.setColor(ink);
                for(int row=0;row<Math.min(8,sheet.rows().size());row++)g.drawString(shortText(sheet.rows().get(row).get(col),9),x,112+row*30);
            }
            g.drawString("共 "+sheet.rows().size()+" 条",554,42);return;
        }
        var all=points(t,sheet);
        int n=Math.min(8,all.size()); if(n==0) {g.drawString("暂无匹配数据",270,178);return;}
        if(all.size()>n) g.drawString("展示前 8 / "+all.size(),550,44);
        double max=Math.max(1,all.stream().mapToDouble(Point::value).max().orElse(1));
        double sum=all.stream().mapToDouble(Point::value).sum();
        int previous=0, angle=0;
        boolean pie=t.type().equals("pie")||t.type().equals("ring");
        for(int i=0;i<n;i++) {
            var p=all.get(i); int x=36+(2*i+1)*315/n, y=285-(int)(182*p.value()/max);
            String value=number(p.value())+(Set.of("local","compliance","legacy","risks").contains(t.metric())?"%":"");
            var color=new Color(accent.getRed(),accent.getGreen(),accent.getBlue(),255-25*i);
            g.setColor(color);
            switch(t.type()) {
                case "kpi" -> { g.setFont(new Font("SansSerif",Font.BOLD,n==1?62:24));g.drawString(p.name()+"  "+value,42,n==1?214:87+i*34); }
                case "pie","ring" -> {
                    int arc=sum==0?0:(int)Math.round(p.value()*360/sum);g.fillArc(49,78,248,248,angle,arc);angle+=arc;
                    if(t.type().equals("ring")){g.setColor(Color.WHITE);g.fillOval(105,134,136,136);}
                    if(t.legend()){g.setColor(color);g.fillRect(334,75+i*33,14,14);g.setColor(ink);g.drawString(shortText(p.name(),11)+"  "+value,357,88+i*33);}
                }
                case "heat" -> {
                    int left=26+i%4*168, top=74+i/4*132;
                    g.setColor(new Color(accent.getRed(),accent.getGreen(),accent.getBlue(),32+(int)(190*p.value()/max)));g.fillRoundRect(left,top,158,122,10,10);
                    g.setColor(p.value()/max>.65?Color.WHITE:ink);if(t.legend())g.drawString(shortText(p.name(),8),left+8,top+44);g.drawString(value,left+8,top+85);
                }
                default -> {
                    if(t.type().equals("line")){g.setColor(accent);g.setStroke(new BasicStroke(3));if(i>0)g.drawLine(36+(2*i-1)*315/n,previous,x,y);g.fillOval(x-6,y-6,12,12);previous=y;}
                    else g.fillRoundRect(x-21,y,42,286-y,6,6);
                    g.setColor(ink);g.drawString(value,x-20,y-12);if(t.legend())g.drawString(shortText(p.name(),Math.min(12,36/n)),x-32,315);
                }
            }
        }
        if(pie && sum==0) {g.setColor(ink);g.drawString("合计 0",142,195);}
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public byte[] png(CurrentUser actor,Board board,LocalDate start,LocalDate end,boolean single) throws IOException {
        validate(board); int cols=board.tiles().size()==1?1:2, top=single?0:76;
        var image=new BufferedImage(cols*720,top+360*((board.tiles().size()+cols-1)/cols),BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0xf4f5f8));g.fillRect(0,0,image.getWidth(),image.getHeight());
        if(!single){g.setColor(new Color(0xc00000));g.setFont(new Font("SansSerif",Font.BOLD,30));g.drawString(board.name(),22,49);}
        var cache=new HashMap<ReportSheets.Filter,ReportSheets.Sheet>(); int i=0;
        for(var tile:board.tiles()) {
            var filter=new ReportSheets.Filter(tile.metric(),start,end,tile.business(),tile.severity());
            var sheet=cache.computeIfAbsent(filter,f->sheets.read(actor,f));
            var cell=(Graphics2D)g.create(720*(i%cols),top+360*(i/cols),720,360);paint(cell,tile,sheet,actor);cell.dispose();i++;
        }
        g.dispose();var bytes=new ByteArrayOutputStream();ImageIO.write(image,"png",bytes);return bytes.toByteArray();
    }
}
