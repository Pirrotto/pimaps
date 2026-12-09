package app.organicmaps.sdk.util.log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

class ZipLogsTask implements Runnable
{
  private static final String TAG = ZipLogsTask.class.getSimpleName();

  @NonNull
  private final String mLogsPath;
  @NonNull
  private final List<String> mExtraFiles;
  @NonNull
  private final String mZipPath;
  @Nullable
  private final LogsManager.OnZipCompletedListener mOnCompletedListener;

  ZipLogsTask(@NonNull String logsPath, @Nullable List<String> extraFiles, @NonNull String zipPath,
              @NonNull LogsManager.OnZipCompletedListener onCompletedListener)
  {
    mLogsPath = logsPath;
    mExtraFiles = extraFiles != null ? extraFiles : new ArrayList<String>();
    mZipPath = zipPath;
    mOnCompletedListener = onCompletedListener;
  }

  @Override
  public void run()
  {
    saveSystemLogcat(mLogsPath);
    final boolean success = zipFileAtPath(mLogsPath, mExtraFiles, mZipPath);
    if (mOnCompletedListener != null)
      mOnCompletedListener.onCompleted(success, mZipPath);
  }

  private boolean zipFileAtPath(@NonNull String sourcePath, @NonNull List<String> extraFiles,
                                @NonNull String toLocation)
  {
    File sourceFile = new File(sourcePath);
    if (!sourceFile.isDirectory())
      return false;
    try (FileOutputStream dest = new FileOutputStream(toLocation, false);
         ZipOutputStream out = new ZipOutputStream(new BufferedOutputStream(dest)))
    {
      zipSubFolder(out, sourceFile, sourceFile.getPath().length() + 1);
      for (String file : extraFiles)
      {
        zipFile(out, new File(file), file.lastIndexOf("/") + 1);
      }
    }
    catch (Exception e)
    {
      Logger.e(TAG, "Failed to zip file '" + sourcePath + "' to location '" + toLocation + "'", e);
      return false;
    }
    return true;
  }

  private void zipSubFolder(ZipOutputStream out, File folder, int basePathLength) throws IOException
  {
    File[] fileList = folder.listFiles();
    if (fileList == null)
      throw new IOException("Can't get files list of " + folder.getPath());

    for (File file : fileList)
    {
      if (file.isDirectory())
      {
        zipSubFolder(out, file, basePathLength);
      }
      else
      {
        zipFile(out, file, basePathLength);
      }
    }
  }

  private void zipFile(ZipOutputStream out, File file, int basePathLength) throws IOException
  {
    final int bufSize = 8 * 1024;
    byte[] data = new byte[bufSize];
    String unmodifiedFilePath = file.getPath();
    String relativePath = unmodifiedFilePath.substring(basePathLength);
    // PiMaps: text logs are cleaned once more while zipping (older lines, logcat, extra files).
    if (isTextLog(relativePath))
    {
      out.putNextEntry(new ZipEntry(relativePath));
      try (java.io.BufferedReader reader = new java.io.BufferedReader(new java.io.InputStreamReader(
               new FileInputStream(unmodifiedFilePath), java.nio.charset.StandardCharsets.UTF_8)))
      {
        String line;
        while ((line = reader.readLine()) != null)
          out.write((LogSanitizer.clean(line) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
      return;
    }
    try (FileInputStream fi = new FileInputStream(unmodifiedFilePath);
         BufferedInputStream origin = new BufferedInputStream(fi, bufSize))
    {
      ZipEntry entry = new ZipEntry(relativePath);
      out.putNextEntry(entry);
      int count;
      while ((count = origin.read(data, 0, bufSize)) != -1)
      {
        out.write(data, 0, count);
      }
    }
  }

  private static boolean isTextLog(@NonNull String name)
  {
    final String lower = name.toLowerCase(java.util.Locale.ROOT);
    // PiMaps: also the rotated app.log.1.
    return lower.endsWith(".log") || lower.endsWith(".txt") || lower.matches(".*\\.log\\.\\d+");
  }

  private void saveSystemLogcat(String path)
  {
    final String cmd = "logcat -d -v time";
    Process process;
    try
    {
      process = Runtime.getRuntime().exec(cmd);
    }
    catch (IOException e)
    {
      Logger.e(TAG, "Failed to get system logcat", e);
      return;
    }

    path += File.separator + "logcat.log";
    final File file = new File(path);
    try (java.io.BufferedReader reader =
             new java.io.BufferedReader(new InputStreamReader(process.getInputStream()), 10000);
         FileWriter writer = new FileWriter(file))
    {
      writer.write(LogsManager.INSTANCE.getSystemInformation());
      // PiMaps: logcat is cleaned line by line before it reaches the file.
      String line;
      while ((line = reader.readLine()) != null)
        writer.write(LogSanitizer.clean(line) + "\n");
    }
    catch (Throwable e)
    {
      Logger.e(TAG, "Failed to save system logcat to " + path, e);
    }
  }
}
