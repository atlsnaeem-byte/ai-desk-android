package com.example.chatgptvoicetester;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
 private static final int CAPTURE=41, MIC=42;
 private TextView status; private AudioRecord record; private MediaProjection projection; private volatile boolean running=false;
 private MediaProjectionManager manager;
 @Override public void onCreate(Bundle b){super.onCreate(b); manager=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
 LinearLayout layout=new LinearLayout(this);layout.setOrientation(1);layout.setPadding(36,50,36,36);
 TextView title=new TextView(this);title.setText("ChatGPT Voice Capture Tester\\nThis does not boost volume.");title.setTextSize(23);layout.addView(title);
 status=new TextView(this);status.setText("Tap Start, allow screen/audio capture, then play ChatGPT voice. No audio is stored or uploaded.");status.setTextSize(18);layout.addView(status);
 Button start=new Button(this);start.setText("START TEST");layout.addView(start);start.setOnClickListener(v->startTest());
 Button stop=new Button(this);stop.setText("STOP");layout.addView(stop);stop.setOnClickListener(v->stopTest());setContentView(layout);}
 private void startTest(){if(Build.VERSION.SDK_INT<29){status.setText("Android 10+ required");return;} if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},MIC);return;}startActivityForResult(manager.createScreenCaptureIntent(),CAPTURE);}
 @Override public void onRequestPermissionsResult(int req,String[] permissions,int[] grants){super.onRequestPermissionsResult(req,permissions,grants);if(req==MIC&&grants.length>0&&grants[0]==PackageManager.PERMISSION_GRANTED)startTest();else status.setText("Audio permission denied");}
 @Override protected void onActivityResult(int req,int result,Intent data){super.onActivityResult(req,result,data);if(req!=CAPTURE)return;if(result!=RESULT_OK||data==null){status.setText("Capture permission declined");return;}try{projection=manager.getMediaProjection(result,data);
 AudioPlaybackCaptureConfiguration config=new AudioPlaybackCaptureConfiguration.Builder(projection).addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA).addMatchingUsage(android.media.AudioAttributes.USAGE_GAME).build();
 int rate=16000;int min=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);int size=Math.max(min,4096);
 record=new AudioRecord.Builder().setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()).setBufferSizeInBytes(size).setAudioPlaybackCaptureConfig(config).build();record.startRecording();running=true;status.setText("Listening for capturable playback. Play ChatGPT voice now.");
 new Thread(()->{short[] buf=new short[2048];while(running){int n=record.read(buf,0,buf.length);if(n>0){double sum=0;for(int i=0;i<n;i++)sum+=(double)buf[i]*buf[i];double rms=Math.sqrt(sum/n)/32768.0;final int level=(int)(rms*1000);runOnUiThread(()->status.setText("Captured audio level: "+level+" / 1000\\nA zero level during ChatGPT speech may mean capture is blocked. Other sounds can also affect this test."));}}},"capture-meter").start();
 }catch(Exception e){status.setText("Capture unavailable: "+e.getClass().getSimpleName());stopTest();}}
 private void stopTest(){running=false;if(record!=null){try{record.stop();}catch(Exception ignored){}record.release();record=null;}if(projection!=null){projection.stop();projection=null;}if(status!=null)status.setText("Stopped. No audio saved.");}
 @Override protected void onDestroy(){stopTest();super.onDestroy();}
}
