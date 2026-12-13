package com.thermalcore.hybrid;
import android.content.*;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
public final class MessageVideoProvider extends ContentProvider {
 @Override public boolean onCreate(){return true;}
 private File file(Uri u)throws FileNotFoundException{if(u.getPathSegments().size()!=1)throw new FileNotFoundException();String n=u.getLastPathSegment();if(n==null||!n.matches("thermal-[0-9a-f]{32}\\.mp4"))throw new FileNotFoundException();File f=new File(new File(getContext().getCacheDir(),"message_video"),n);if(!f.isFile())throw new FileNotFoundException();return f;}
 @Override public String getType(Uri u){return "video/mp4";}
 @Override public ParcelFileDescriptor openFile(Uri u,String mode)throws FileNotFoundException{if(!"r".equals(mode))throw new FileNotFoundException("read only");return ParcelFileDescriptor.open(file(u),ParcelFileDescriptor.MODE_READ_ONLY);}
 @Override public Cursor query(Uri u,String[] projection,String selection,String[] args,String sort){String[] cols=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;MatrixCursor c=new MatrixCursor(cols);try{File f=file(u);Object[] values=new Object[cols.length];for(int i=0;i<cols.length;i++){if(OpenableColumns.DISPLAY_NAME.equals(cols[i]))values[i]="thermal-message.mp4";else if(OpenableColumns.SIZE.equals(cols[i]))values[i]=f.length();}c.addRow(values);}catch(FileNotFoundException ignored){}return c;}
 @Override public Uri insert(Uri u,ContentValues v){throw new UnsupportedOperationException();}
 @Override public int update(Uri u,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
 @Override public int delete(Uri u,String s,String[] a){throw new UnsupportedOperationException();}
}
